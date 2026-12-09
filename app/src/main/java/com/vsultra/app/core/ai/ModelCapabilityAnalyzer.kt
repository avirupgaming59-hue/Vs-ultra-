package com.vsultra.app.core.ai

import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.DiscoveredAiModel
import com.vsultra.app.domain.ModelStrengthCategory
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Benchmarks discovered models (with HTTP 429 rate-limit backoff), categorizes each into
 * COMPLEX_CODING, FAST_AUTOCOMPLETE, TERMINAL_ERROR_FIX, ARCHITECTURE_REASONING, or GENERAL_CHAT,
 * and persists the capability knowledge base to `internal/ai/model_knowledge_base.json`.
 */
class ModelCapabilityAnalyzer(
    private val storage: InternalStorageManager,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val aiDir: File by lazy {
        File(storage.internalRoot, "ai").apply { mkdirs() }
    }

    val knowledgeBaseFile: File
        get() = File(aiDir, "model_knowledge_base.json")

    private val _profiles = MutableStateFlow(loadKnowledgeBaseInternal())
    val profiles: StateFlow<List<AnalyzedModelProfile>> = _profiles.asStateFlow()

    fun loadKnowledgeBase(): List<AnalyzedModelProfile> {
        val loaded = loadKnowledgeBaseInternal()
        _profiles.value = loaded
        return loaded
    }

    private fun loadKnowledgeBaseInternal(): List<AnalyzedModelProfile> {
        if (!knowledgeBaseFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AnalyzedModelProfile>>(knowledgeBaseFile.readText())
        }.getOrDefault(emptyList())
    }

    suspend fun analyzeModels(
        models: List<DiscoveredAiModel>,
        providersBySlot: Map<ProviderSlotId, ProviderConfig>,
        runLiveProbes: Boolean = true,
        maxLiveProbes: Int = 12,
    ): List<AnalyzedModelProfile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<AnalyzedModelProfile>()
        var liveProbesExecuted = 0

        for (model in models) {
            val provider = providersBySlot[model.providerSlot]
            val profile = if (runLiveProbes && provider != null && provider.isConfigured && liveProbesExecuted < maxLiveProbes) {
                liveProbesExecuted++
                benchmarkSingleModel(model, provider)
            } else {
                buildHeuristicProfile(model, latencyMs = estimateBaselineLatency(model), reachable = true, notes = "Metadata profile")
            }
            out += profile
        }

        val sorted = out.sortedWith(
            compareByDescending<AnalyzedModelProfile> { it.reachable }
                .thenByDescending { it.codeAccuracyScore + it.structuredJsonScore }
                .thenBy { it.latencyMs },
        )
        saveKnowledgeBaseAtomically(sorted)
        _profiles.value = sorted
        sorted
    }

    private suspend fun benchmarkSingleModel(
        model: DiscoveredAiModel,
        provider: ProviderConfig,
    ): AnalyzedModelProfile {
        var backoffMs = 400L
        repeat(3) { attempt ->
            val start = System.currentTimeMillis()
            val probeResult = runCatching { executeBenchmarkProbe(model, provider) }
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)

            val response = probeResult.getOrNull()
            if (response != null) {
                if (response.httpCode == 429 && attempt < 2) {
                    val retrySec = response.retryAfterSec?.coerceIn(1L, 4L)
                    delay(retrySec?.times(1000L) ?: backoffMs)
                    backoffMs *= 2
                    return@repeat
                }
                if (response.httpCode in 200..299) {
                    val jsonScore = scoreJsonOutput(response.text)
                    val codeScore = scoreCodeOutput(response.text, model)
                    val strength = classifyStrength(model, elapsed, jsonScore, codeScore)
                    return AnalyzedModelProfile(
                        model = model,
                        strength = strength,
                        latencyMs = elapsed,
                        structuredJsonScore = jsonScore,
                        codeAccuracyScore = codeScore,
                        supportsToolCalling = model.supportsToolCalling,
                        reachable = true,
                        notes = "Live probe HTTP ${response.httpCode} (${elapsed}ms)",
                    )
                }
                if (response.httpCode == 401 || response.httpCode == 403) {
                    return buildHeuristicProfile(model, elapsed, reachable = false, notes = "Auth HTTP ${response.httpCode}")
                }
            }
            if (attempt < 2) delay(backoffMs)
            backoffMs *= 2
        }
        return buildHeuristicProfile(model, estimateBaselineLatency(model), reachable = false, notes = "Probe timed out / fallback profile")
    }

    private data class ProbeHttpResponse(
        val httpCode: Int,
        val text: String,
        val retryAfterSec: Long?,
    )

    private fun executeBenchmarkProbe(model: DiscoveredAiModel, provider: ProviderConfig): ProbeHttpResponse {
        val probePrompt = """Reply with compact JSON only: {"status":"ok","code":"fun sum(a:Int,b:Int)=a+b"}"""
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val req = when (provider.apiType) {
            ProviderApiType.OPENAI_COMPATIBLE -> {
                val base = provider.baseUrl.trim().trimEnd('/')
                val endpoint = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
                val payload = JSONObject()
                    .put("model", model.id)
                    .put("temperature", 0.0)
                    .put("max_tokens", 80)
                    .put(
                        "messages",
                        JSONArray().put(
                            JSONObject().put("role", "user").put("content", probePrompt),
                        ),
                    )
                Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer ${provider.apiKey}")
                    .post(payload.toString().toRequestBody(mediaType))
                    .build()
            }
            ProviderApiType.GEMINI_COMPATIBLE -> {
                val base = provider.baseUrl.trim().trimEnd('/')
                val prefix = if (base.endsWith("/v1beta")) base else "$base/v1beta"
                val encodedKey = URLEncoder.encode(provider.apiKey.trim(), "UTF-8")
                val endpoint = "$prefix/models/${model.id}:generateContent?key=$encodedKey"
                val payload = JSONObject().put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", probePrompt)),
                        ),
                    ),
                )
                Request.Builder()
                    .url(endpoint)
                    .post(payload.toString().toRequestBody(mediaType))
                    .build()
            }
        }

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val retryAfter = resp.header("Retry-After")?.toLongOrNull()
            val extracted = if (resp.isSuccessful) extractModelText(raw, provider.apiType) else raw
            return ProbeHttpResponse(resp.code, extracted, retryAfter)
        }
    }

    private fun extractModelText(raw: String, apiType: ProviderApiType): String = runCatching {
        val obj = JSONObject(raw)
        when (apiType) {
            ProviderApiType.OPENAI_COMPATIBLE ->
                obj.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", raw)
            ProviderApiType.GEMINI_COMPATIBLE ->
                obj.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .optString("text", raw)
        }
    }.getOrDefault(raw)

    internal fun buildHeuristicProfile(
        model: DiscoveredAiModel,
        latencyMs: Long,
        reachable: Boolean,
        notes: String,
    ): AnalyzedModelProfile {
        val lower = model.id.lowercase()
        val jsonScore = if (model.supportsToolCalling || lower.contains("pro") || lower.contains("gpt-4") || lower.contains("claude") || lower.contains("coder")) 0.9f else 0.72f
        val codeScore = when {
            lower.contains("coder") || lower.contains("sonnet") || lower.contains("opus") ||
                lower.contains("gpt-4") || lower.contains("o3") || lower.contains("pro") || lower.contains("r1") -> 0.95f
            lower.contains("flash") || lower.contains("mini") || lower.contains("haiku") || lower.contains("nano") -> 0.80f
            else -> 0.75f
        }
        return AnalyzedModelProfile(
            model = model,
            strength = classifyStrength(model, latencyMs, jsonScore, codeScore),
            latencyMs = latencyMs,
            structuredJsonScore = jsonScore,
            codeAccuracyScore = codeScore,
            supportsToolCalling = model.supportsToolCalling,
            reachable = reachable,
            notes = notes,
        )
    }

    internal fun classifyStrength(
        model: DiscoveredAiModel,
        latencyMs: Long,
        jsonScore: Float,
        codeScore: Float,
    ): ModelStrengthCategory {
        val lower = model.id.lowercase()
        return when {
            lower.contains("reason") || lower.contains("o1") || lower.contains("o3") ||
                lower.contains("r1") || lower.contains("opus") || lower.contains("architect") ->
                ModelStrengthCategory.ARCHITECTURE_REASONING

            lower.contains("coder") || lower.contains("codex") || lower.contains("sonnet") ||
                (lower.contains("pro") && codeScore >= 0.85f) ||
                (model.contextWindow >= 128_000 && codeScore >= 0.90f && jsonScore >= 0.85f) ->
                ModelStrengthCategory.COMPLEX_CODING

            lower.contains("mini") || lower.contains("flash-lite") || lower.contains("nano") ||
                lower.contains("haiku") || lower.contains("7b") || lower.contains("3b") ->
                if (latencyMs <= 900L) ModelStrengthCategory.FAST_AUTOCOMPLETE else ModelStrengthCategory.TERMINAL_ERROR_FIX

            lower.contains("flash") || lower.contains("turbo") ->
                ModelStrengthCategory.TERMINAL_ERROR_FIX

            else -> ModelStrengthCategory.GENERAL_CHAT
        }
    }

    private fun scoreJsonOutput(text: String): Float {
        val trimmed = text.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) {
            val candidate = trimmed.substring(start, end + 1)
            if (runCatching { JSONObject(candidate) }.isSuccess) return 1.0f
        }
        return if (trimmed.contains("ok", ignoreCase = true)) 0.65f else 0.4f
    }

    private fun scoreCodeOutput(text: String, model: DiscoveredAiModel): Float {
        var score = 0.5f
        if (text.contains("fun ") || text.contains("def ") || text.contains("function ") || text.contains("sum(")) score += 0.35f
        if (text.contains("{") || text.contains("=>") || text.contains("```")) score += 0.15f
        if (model.id.contains("coder", ignoreCase = true) || model.id.contains("pro", ignoreCase = true)) {
            score = score.coerceAtLeast(0.85f)
        }
        return score.coerceIn(0f, 1f)
    }

    private fun estimateBaselineLatency(model: DiscoveredAiModel): Long {
        val lower = model.id.lowercase()
        return when {
            lower.contains("lite") || lower.contains("mini") || lower.contains("nano") -> 320L
            lower.contains("flash") || lower.contains("haiku") || lower.contains("turbo") -> 540L
            lower.contains("pro") || lower.contains("sonnet") || lower.contains("gpt-4") -> 1150L
            else -> 800L
        }
    }

    private fun saveKnowledgeBaseAtomically(profiles: List<AnalyzedModelProfile>) {
        runCatching {
            aiDir.mkdirs()
            val tmp = File(aiDir, "model_knowledge_base.json.tmp")
            tmp.writeText(json.encodeToString(profiles))
            if (!tmp.renameTo(knowledgeBaseFile)) {
                knowledgeBaseFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }
}
