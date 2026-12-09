package com.vsultra.app.core.ai

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.DiscoveredAiModel
import com.vsultra.app.domain.ModelPricingTier
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class DiscoveryBatchOutcome(
    val models: List<DiscoveredAiModel>,
    val providerErrors: Map<ProviderSlotId, String>,
    val catalogPath: String,
)

/**
 * Queries enabled AI providers (`OpenAI /v1/models` and `Gemini /v1beta/models?key=...`),
 * normalizes model metadata (context limits, pricing FREE/PREMIUM, modalities, tool-calling),
 * and caches the catalog locally inside `internal/ai/ai_models_catalog.json`.
 */
class ModelDiscoveryManager(
    private val storage: InternalStorageManager,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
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

    val catalogFile: File
        get() = File(aiDir, "ai_models_catalog.json")

    private val _catalog = MutableStateFlow(loadCachedCatalogInternal())
    val catalog: StateFlow<List<DiscoveredAiModel>> = _catalog.asStateFlow()

    fun loadCachedCatalog(): List<DiscoveredAiModel> {
        val loaded = loadCachedCatalogInternal()
        _catalog.value = loaded
        return loaded
    }

    private fun loadCachedCatalogInternal(): List<DiscoveredAiModel> {
        if (!catalogFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DiscoveredAiModel>>(catalogFile.readText())
        }.getOrDefault(emptyList())
    }

    suspend fun refreshModels(providers: List<ProviderConfig>): DiscoveryBatchOutcome = withContext(Dispatchers.IO) {
        val discovered = mutableListOf<DiscoveredAiModel>()
        val errors = linkedMapOf<ProviderSlotId, String>()

        providers.filter { it.isConfigured }.forEach { provider ->
            runCatching { fetchFromProvider(provider) }
                .onSuccess { list -> discovered.addAll(list) }
                .onFailure { err ->
                    errors[provider.slot] = CommandSafetyValidator.redactSecrets(
                        err.message ?: "Model discovery failed for ${provider.providerName}",
                    )
                }
        }

        val deduped = discovered.distinctBy { "${it.providerSlot.name}:${it.id}" }
        saveCatalogAtomically(deduped)
        _catalog.value = deduped
        DiscoveryBatchOutcome(
            models = deduped,
            providerErrors = errors,
            catalogPath = catalogFile.absolutePath,
        )
    }

    private fun fetchFromProvider(provider: ProviderConfig): List<DiscoveredAiModel> {
        return when (provider.apiType) {
            ProviderApiType.OPENAI_COMPATIBLE -> fetchOpenAiCompatibleModels(provider)
            ProviderApiType.GEMINI_COMPATIBLE -> fetchGeminiCompatibleModels(provider)
        }
    }

    private fun fetchOpenAiCompatibleModels(provider: ProviderConfig): List<DiscoveredAiModel> {
        val url = buildOpenAiModelsUrl(provider.baseUrl)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${provider.apiKey}")
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}: ${CommandSafetyValidator.redactSecrets(raw.take(180))}")
            }
            return parseOpenAiModelsJson(raw, provider)
        }
    }

    private fun fetchGeminiCompatibleModels(provider: ProviderConfig): List<DiscoveredAiModel> {
        val url = buildGeminiModelsUrl(provider.baseUrl, provider.apiKey)
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}: ${CommandSafetyValidator.redactSecrets(raw.take(180))}")
            }
            return parseGeminiModelsJson(raw, provider)
        }
    }

    internal fun parseOpenAiModelsJson(rawJson: String, provider: ProviderConfig): List<DiscoveredAiModel> {
        val root = JSONObject(rawJson)
        val data = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
        val out = mutableListOf<DiscoveredAiModel>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) continue
            val ownedBy = obj.optString("owned_by", provider.providerName)
            val topProv = obj.optJSONObject("top_provider")
            val ctxWindow = listOf(
                obj.optInt("context_window", 0),
                obj.optInt("context_length", 0),
                obj.optInt("inputTokenLimit", 0),
                topProv?.optInt("context_length", 0) ?: 0,
            ).firstOrNull { it > 0 } ?: 128_000
            val outTokens = listOf(
                obj.optInt("outputTokenLimit", 0),
                obj.optInt("max_output_tokens", 0),
                topProv?.optInt("max_completion_tokens", 0) ?: 0,
            ).firstOrNull { it > 0 } ?: 8_192

            val pricingObj = obj.optJSONObject("pricing")
            val pricing = classifyOpenAiPricing(id, pricingObj, obj.optString("pricing_tier", ""))
            val modalities = extractModalities(id, obj)
            val supportsTools = "tool_calling" in modalities

            out += DiscoveredAiModel(
                id = id,
                providerSlot = provider.slot,
                providerName = provider.providerName,
                apiType = ProviderApiType.OPENAI_COMPATIBLE,
                ownedBy = ownedBy,
                contextWindow = ctxWindow,
                inputTokenLimit = ctxWindow,
                outputTokenLimit = outTokens,
                pricing = pricing,
                modalities = modalities,
                supportsToolCalling = supportsTools,
            )
        }
        return out
    }

    internal fun parseGeminiModelsJson(rawJson: String, provider: ProviderConfig): List<DiscoveredAiModel> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("models") ?: JSONArray()
        val out = mutableListOf<DiscoveredAiModel>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawName = obj.optString("name", obj.optString("id", "")).trim()
            if (rawName.isEmpty()) continue
            val cleanId = rawName.removePrefix("models/")
            val inputLimit = obj.optInt("inputTokenLimit", 32_768).coerceAtLeast(1024)
            val outputLimit = obj.optInt("outputTokenLimit", 8_192).coerceAtLeast(512)
            val methods = obj.optJSONArray("supportedGenerationMethods")
            val methodSet = buildSet {
                if (methods != null) {
                    for (m in 0 until methods.length()) add(methods.optString(m))
                }
            }
            if (methodSet.isNotEmpty() && "generateContent" !in methodSet && "streamGenerateContent" !in methodSet) {
                continue
            }
            val lowerId = cleanId.lowercase()
            val pricing = when {
                obj.optString("pricing_tier", "").equals("free", ignoreCase = true) -> ModelPricingTier.FREE
                obj.optString("pricing_tier", "").equals("premium", ignoreCase = true) -> ModelPricingTier.PREMIUM
                lowerId.contains("pro") || lowerId.contains("ultra") -> ModelPricingTier.PREMIUM
                else -> ModelPricingTier.FREE
            }
            val modalities = buildList {
                add("text")
                add("code")
                if (lowerId.contains("gemini") || lowerId.contains("vision") || lowerId.contains("pro") || lowerId.contains("flash")) {
                    add("vision")
                }
                if (!lowerId.contains("embedding") && !lowerId.contains("aqa") && !lowerId.contains("lite")) {
                    add("tool_calling")
                }
            }.distinct()

            out += DiscoveredAiModel(
                id = cleanId,
                providerSlot = provider.slot,
                providerName = provider.providerName,
                apiType = ProviderApiType.GEMINI_COMPATIBLE,
                ownedBy = obj.optString("baseModelId", "google").ifBlank { "google" },
                contextWindow = inputLimit,
                inputTokenLimit = inputLimit,
                outputTokenLimit = outputLimit,
                pricing = pricing,
                modalities = modalities,
                supportsToolCalling = "tool_calling" in modalities,
            )
        }
        return out
    }

    private fun classifyOpenAiPricing(
        modelId: String,
        pricingObj: JSONObject?,
        explicitTier: String,
    ): ModelPricingTier {
        if (explicitTier.equals("free", ignoreCase = true)) return ModelPricingTier.FREE
        if (explicitTier.equals("premium", ignoreCase = true)) return ModelPricingTier.PREMIUM
        val lower = modelId.lowercase()
        if (lower.endsWith(":free") || lower.contains("-free")) return ModelPricingTier.FREE
        if (pricingObj != null) {
            val promptCost = pricingObj.optString("prompt", "").toDoubleOrNull()
                ?: pricingObj.optDouble("prompt", -1.0).takeIf { it >= 0.0 }
            val compCost = pricingObj.optString("completion", "").toDoubleOrNull()
                ?: pricingObj.optDouble("completion", -1.0).takeIf { it >= 0.0 }
            if (promptCost != null && compCost != null) {
                return if (promptCost <= 0.0 && compCost <= 0.0) ModelPricingTier.FREE else ModelPricingTier.PREMIUM
            }
        }
        return if (
            lower.contains("mini") ||
            lower.contains("flash") ||
            lower.contains("haiku") ||
            lower.contains("7b") ||
            lower.contains("8b") ||
            lower.contains("local")
        ) {
            ModelPricingTier.FREE
        } else {
            ModelPricingTier.PREMIUM
        }
    }

    private fun extractModalities(modelId: String, obj: JSONObject): List<String> {
        val result = linkedSetOf("text", "code")
        val lower = modelId.lowercase()
        val modalitiesArr = obj.optJSONArray("modalities")
        if (modalitiesArr != null) {
            for (i in 0 until modalitiesArr.length()) {
                val m = modalitiesArr.optString(i).lowercase()
                if (m.contains("image") || m.contains("vision")) result += "vision"
                if (m.contains("tool")) result += "tool_calling"
            }
        }
        val archModality = obj.optJSONObject("architecture")?.optString("modality", "")?.lowercase().orEmpty()
        if (archModality.contains("image") || lower.contains("vision") || lower.contains("vl") ||
            lower.contains("gpt-4o") || lower.contains("claude-3") || lower.contains("gemini")
        ) {
            result += "vision"
        }
        val supportedParams = obj.optJSONArray("supported_parameters")
        var explicitTools = false
        if (supportedParams != null) {
            for (i in 0 until supportedParams.length()) {
                if (supportedParams.optString(i).contains("tool", ignoreCase = true)) {
                    explicitTools = true
                }
            }
        }
        if (explicitTools || (
                !lower.contains("instruct") &&
                    !lower.contains("embed") &&
                    !lower.contains("tts") &&
                    !lower.contains("whisper")
                )
        ) {
            result += "tool_calling"
        }
        return result.toList()
    }

    private fun saveCatalogAtomically(models: List<DiscoveredAiModel>) {
        runCatching {
            aiDir.mkdirs()
            val tmp = File(aiDir, "ai_models_catalog.json.tmp")
            tmp.writeText(json.encodeToString(models))
            if (!tmp.renameTo(catalogFile)) {
                catalogFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    companion object {
        fun buildOpenAiModelsUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return if (clean.endsWith("/v1")) "$clean/models" else "$clean/v1/models"
        }

        fun buildGeminiModelsUrl(baseUrl: String, apiKey: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
            return if (clean.endsWith("/v1beta")) {
                "$clean/models?key=$encodedKey"
            } else {
                "$clean/v1beta/models?key=$encodedKey"
            }
        }
    }
}
