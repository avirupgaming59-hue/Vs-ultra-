package com.vsultra.app.core.ai

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiDiscoveryStatus
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.ChatMessage
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.ModelPricingTier
import com.vsultra.app.domain.ModelStrengthCategory
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class RoutingDecision(
    val selectedModelId: String,
    val selectedProviderSlot: ProviderSlotId,
    val targetCategory: ModelStrengthCategory,
    val pricingTier: ModelPricingTier,
    val failoverAttempts: List<String> = emptyList(),
)

data class OrchestratedReply(
    val text: String,
    val decision: RoutingDecision,
)

/**
 * Self-teaching Smart AI Router combining `model_knowledge_base.json` + `CodingPlaybookProvider`.
 * Routes heavy architecture/multi-file coding to top COMPLEX_CODING / ARCHITECTURE_REASONING models,
 * fast terminal fixes to low-latency FREE models, and automatically fails over on HTTP 429/401/5xx
 * across the 3 encrypted providers.
 */
class AiOrchestratorRouter(
    val providerStore: ProviderConfigStore,
    val discoveryManager: ModelDiscoveryManager,
    val analyzer: ModelCapabilityAnalyzer,
    val playbookProvider: CodingPlaybookProvider,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build(),
) {
    private val _discoveryStatus = MutableStateFlow(
        AiDiscoveryStatus(
            lastUpdatedAt = discoveryManager.catalogFile.takeIf { it.exists() }?.lastModified() ?: 0L,
            summaryText = if (analyzer.profiles.value.isNotEmpty()) {
                "Loaded ${analyzer.profiles.value.size} analyzed model(s) from cache."
            } else {
                "Configure Provider 1–3 URLs & keys, then tap Discover & Analyze Models."
            },
        ),
    )
    val discoveryStatus: StateFlow<AiDiscoveryStatus> = _discoveryStatus.asStateFlow()

    private val _lastRoutingDecision = MutableStateFlow<RoutingDecision?>(null)
    val lastRoutingDecision: StateFlow<RoutingDecision?> = _lastRoutingDecision.asStateFlow()

    suspend fun discoverAndAnalyzeAll(runLiveProbes: Boolean = true): List<AnalyzedModelProfile> {
        val enabled = providerStore.getEnabledConfiguredProviders()
        if (enabled.isEmpty()) {
            _discoveryStatus.value = AiDiscoveryStatus(
                isDiscovering = false,
                isAnalyzing = false,
                summaryText = "No enabled providers configured with Base URL & API key.",
            )
            return emptyList()
        }

        _discoveryStatus.value = _discoveryStatus.value.copy(
            isDiscovering = true,
            isAnalyzing = false,
            summaryText = "Discovering models from ${enabled.size} provider(s)...",
            providerErrors = emptyMap(),
        )

        val batch = discoveryManager.refreshModels(enabled)
        _discoveryStatus.value = _discoveryStatus.value.copy(
            isDiscovering = false,
            isAnalyzing = true,
            summaryText = "Benchmarking ${batch.models.size} model(s) & building model_knowledge_base.json...",
            providerErrors = batch.providerErrors,
        )

        val analyzed = analyzer.analyzeModels(
            models = batch.models,
            providersBySlot = enabled.associateBy { it.slot },
            runLiveProbes = runLiveProbes,
        )

        val freeCount = analyzed.count { it.model.pricing == ModelPricingTier.FREE }
        val premCount = analyzed.count { it.model.pricing == ModelPricingTier.PREMIUM }
        _discoveryStatus.value = AiDiscoveryStatus(
            isDiscovering = false,
            isAnalyzing = false,
            lastUpdatedAt = System.currentTimeMillis(),
            summaryText = "Ready: ${analyzed.size} models ($freeCount Free, $premCount Premium) across ${enabled.size} provider(s).",
            providerErrors = batch.providerErrors,
        )
        return analyzed
    }

    fun buildEnrichedSystemInstruction(
        baseInstruction: String,
        role: ChatRole,
        compactPlaybook: Boolean = false,
    ): String {
        val selfTeachingBlock = playbookProvider.buildSelfTeachingSystemContext(
            role = role,
            analyzedProfiles = analyzer.profiles.value,
            includeCompactSummary = compactPlaybook,
        )
        return "$baseInstruction\n\n$selfTeachingBlock"
    }

    fun inferTargetCategory(
        prompt: String,
        role: ChatRole,
        mode: AiExecutionMode,
    ): ModelStrengthCategory {
        val lower = prompt.lowercase()
        return when {
            lower.contains("fix with ai") ||
                role == ChatRole.DEBUGGER ||
                lower.contains("stack trace") ||
                lower.contains("traceback") ||
                lower.contains("eaddrinuse") ||
                lower.contains("unresolved reference") ||
                lower.contains("exit code") ||
                lower.contains("fix error") -> ModelStrengthCategory.TERMINAL_ERROR_FIX

            role == ChatRole.ARCHITECT ||
                mode == AiExecutionMode.MAX ||
                lower.contains("architecture") ||
                lower.contains("refactor") ||
                lower.contains("multi-file") ||
                lower.contains("qemu") ||
                lower.contains("build ") -> ModelStrengthCategory.COMPLEX_CODING

            role == ChatRole.SECURITY -> ModelStrengthCategory.ARCHITECTURE_REASONING

            prompt.length < 72 && (lower.contains("complete") || lower.contains("snippet") || lower.contains("quick")) ->
                ModelStrengthCategory.FAST_AUTOCOMPLETE

            else -> if (role == ChatRole.CODER) ModelStrengthCategory.COMPLEX_CODING else ModelStrengthCategory.GENERAL_CHAT
        }
    }

    fun buildCandidateQueue(
        prompt: String,
        role: ChatRole,
        mode: AiExecutionMode,
        explicitModelId: String? = null,
    ): List<AnalyzedModelProfile> {
        val configuredSlots = providerStore.getEnabledConfiguredProviders().associateBy { it.slot }
        if (configuredSlots.isEmpty()) return emptyList()

        val allProfiles = analyzer.profiles.value.ifEmpty {
            discoveryManager.catalog.value.map {
                analyzer.buildHeuristicProfile(it, latencyMs = 600L, reachable = true, notes = "Cached catalog")
            }
        }.filter { it.model.providerSlot in configuredSlots && it.reachable }

        if (allProfiles.isEmpty()) return emptyList()

        val target = inferTargetCategory(prompt, role, mode)

        if (!explicitModelId.isNullOrBlank() && explicitModelId != "auto-router") {
            val cleanRequested = explicitModelId.substringAfter("::")
            val exact = allProfiles.filter { it.model.id == cleanRequested }
            if (exact.isNotEmpty()) {
                val rest = allProfiles.filterNot { it in exact }
                return exact + rest
            }
        }

        val scored = when (target) {
            ModelStrengthCategory.TERMINAL_ERROR_FIX,
            ModelStrengthCategory.FAST_AUTOCOMPLETE -> {
                allProfiles.sortedWith(
                    compareByDescending<AnalyzedModelProfile> { it.model.pricing == ModelPricingTier.FREE }
                        .thenByDescending { it.strength == target || it.strength == ModelStrengthCategory.TERMINAL_ERROR_FIX || it.strength == ModelStrengthCategory.FAST_AUTOCOMPLETE }
                        .thenBy { it.latencyMs }
                        .thenByDescending { it.codeAccuracyScore },
                )
            }

            ModelStrengthCategory.COMPLEX_CODING,
            ModelStrengthCategory.ARCHITECTURE_REASONING -> {
                allProfiles.sortedWith(
                    compareByDescending<AnalyzedModelProfile> {
                        it.strength == ModelStrengthCategory.COMPLEX_CODING ||
                            it.strength == ModelStrengthCategory.ARCHITECTURE_REASONING
                    }
                        .thenByDescending { it.codeAccuracyScore + it.structuredJsonScore }
                        .thenByDescending { it.model.contextWindow }
                        .thenBy { it.latencyMs },
                )
            }

            ModelStrengthCategory.GENERAL_CHAT -> {
                allProfiles.sortedWith(
                    compareByDescending<AnalyzedModelProfile> { it.supportsToolCalling }
                        .thenByDescending { it.codeAccuracyScore }
                        .thenBy { it.latencyMs },
                )
            }
        }

        // Interleave primary best choice followed by failover candidates across other slots
        val primary = scored.first()
        val otherSlotsFirst = scored.drop(1).filter { it.model.providerSlot != primary.model.providerSlot }
        val sameSlotTail = scored.drop(1).filter { it.model.providerSlot == primary.model.providerSlot }
        return listOf(primary) + otherSlotsFirst + sameSlotTail
    }

    suspend fun executeWithFailover(
        prompt: String,
        role: ChatRole,
        mode: AiExecutionMode,
        systemInstruction: String,
        history: List<ChatMessage>,
        tools: AiWorkspaceTools,
        toolDeclarations: List<Pair<String, String>>,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        taskId: String,
        explicitModelId: String? = null,
        onStepExecuted: (AgentExecutionStep) -> Unit = {},
        onPendingConfirmation: (PendingToolConfirmation) -> Unit = {},
        onProgress: suspend (String) -> Unit = {},
    ): Result<OrchestratedReply> = withContext(Dispatchers.IO) {
        val candidates = buildCandidateQueue(prompt, role, mode, explicitModelId)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No discovered models available across enabled providers."))
        }
        val targetCategory = inferTargetCategory(prompt, role, mode)
        val providersBySlot = providerStore.getEnabledConfiguredProviders().associateBy { it.slot }
        val failoverLog = mutableListOf<String>()

        for (candidate in candidates) {
            val provider = providersBySlot[candidate.model.providerSlot] ?: continue
            val attemptResult = runCatching {
                executeOnProvider(
                    provider = provider,
                    modelId = candidate.model.id,
                    prompt = prompt,
                    systemInstruction = systemInstruction,
                    history = history,
                    tools = tools,
                    toolDeclarations = toolDeclarations,
                    scope = scope,
                    workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                    mode = mode,
                    taskId = taskId,
                    onStepExecuted = onStepExecuted,
                    onPendingConfirmation = onPendingConfirmation,
                    onProgress = onProgress,
                )
            }

            if (attemptResult.isSuccess) {
                val decision = RoutingDecision(
                    selectedModelId = candidate.model.id,
                    selectedProviderSlot = provider.slot,
                    targetCategory = targetCategory,
                    pricingTier = candidate.model.pricing,
                    failoverAttempts = failoverLog.toList(),
                )
                _lastRoutingDecision.value = decision
                return@withContext Result.success(OrchestratedReply(attemptResult.getOrThrow(), decision))
            }

            val err = attemptResult.exceptionOrNull()
            val errMsg = CommandSafetyValidator.redactSecrets(err?.message ?: "Unknown provider error")
            failoverLog += "${provider.slot.name}/${candidate.model.id}: $errMsg"
            // Only continue failover for 429/401/5xx or connection issues; log and try next provider
        }

        Result.failure(
            IllegalStateException("All ${candidates.size} multi-provider route(s) failed: ${failoverLog.joinToString(" | ")}"),
        )
    }

    private suspend fun executeOnProvider(
        provider: ProviderConfig,
        modelId: String,
        prompt: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        tools: AiWorkspaceTools,
        toolDeclarations: List<Pair<String, String>>,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        mode: AiExecutionMode,
        taskId: String,
        onStepExecuted: (AgentExecutionStep) -> Unit,
        onPendingConfirmation: (PendingToolConfirmation) -> Unit,
        onProgress: suspend (String) -> Unit,
    ): String {
        return when (provider.apiType) {
            ProviderApiType.OPENAI_COMPATIBLE -> executeOpenAiCompatibleLoop(
                provider = provider,
                modelId = modelId,
                prompt = prompt,
                systemInstruction = systemInstruction,
                history = history,
                tools = tools,
                toolDeclarations = toolDeclarations,
                scope = scope,
                workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                mode = mode,
                taskId = taskId,
                onStepExecuted = onStepExecuted,
                onPendingConfirmation = onPendingConfirmation,
                onProgress = onProgress,
            )
            ProviderApiType.GEMINI_COMPATIBLE -> executeGeminiCompatibleTurn(
                provider = provider,
                modelId = modelId,
                prompt = prompt,
                systemInstruction = systemInstruction,
                history = history,
            )
        }
    }

    private suspend fun executeOpenAiCompatibleLoop(
        provider: ProviderConfig,
        modelId: String,
        prompt: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        tools: AiWorkspaceTools,
        toolDeclarations: List<Pair<String, String>>,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        mode: AiExecutionMode,
        taskId: String,
        onStepExecuted: (AgentExecutionStep) -> Unit,
        onPendingConfirmation: (PendingToolConfirmation) -> Unit,
        onProgress: suspend (String) -> Unit,
    ): String {
        val base = provider.baseUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemInstruction))
            history.filter { it.content.isNotBlank() && !it.isError }.takeLast(12).forEach { msg ->
                put(JSONObject().put("role", if (msg.role == "user") "user" else "assistant").put("content", msg.content))
            }
            put(JSONObject().put("role", "user").put("content", prompt))
        }

        val openAiTools = JSONArray().apply {
            toolDeclarations.forEach { (name, desc) ->
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", name)
                            .put("description", desc)
                            .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject())),
                    ),
                )
            }
        }

        val traceLog = StringBuilder()
        var stepCounter = 0
        while (stepCounter < 15) {
            val payload = JSONObject()
                .put("model", modelId)
                .put("messages", messages)
                .put("temperature", 0.2)
            if (openAiTools.length() > 0) {
                payload.put("tools", openAiTools)
            }

            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${provider.apiKey}")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val respJson = httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code}: ${CommandSafetyValidator.redactSecrets(raw.take(200))}")
                }
                JSONObject(raw)
            }

            val choice = respJson.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val toolCalls = choice.optJSONArray("tool_calls")
            if (toolCalls == null || toolCalls.length() == 0) {
                return choice.optString("content", "Completed.")
            }

            messages.put(choice)
            for (i in 0 until toolCalls.length()) {
                stepCounter++
                val tc = toolCalls.getJSONObject(i)
                val fn = tc.getJSONObject("function")
                val name = fn.optString("name", "").ifBlank { "inspect_workspace" }
                val argsObj = runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrDefault(JSONObject())
                traceLog.append("• `#$stepCounter` `$name` via `${provider.slot.name}/$modelId`\n")
                onProgress("Smart Router executing...\n$traceLog")

                val out = tools.invokeTool(taskId, stepCounter, name, argsObj, scope, workspaceSlugOrProjectId, mode)
                val toolOutput = when (out) {
                    is ToolExecutionOutcome.Executed -> {
                        onStepExecuted(out.step)
                        out.output
                    }
                    is ToolExecutionOutcome.Blocked -> out.reason
                    is ToolExecutionOutcome.NeedsConfirmation -> {
                        onPendingConfirmation(out.confirmation)
                        return "Waiting for your approval to run `$name` (`${out.confirmation.commandOrTarget}`)."
                    }
                }
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tc.optString("id", "call_$stepCounter"))
                        .put("content", toolOutput),
                )
            }
        }
        return "Completed autonomous tool loop ($stepCounter steps)."
    }

    private fun executeGeminiCompatibleTurn(
        provider: ProviderConfig,
        modelId: String,
        prompt: String,
        systemInstruction: String,
        history: List<ChatMessage>,
    ): String {
        val base = provider.baseUrl.trim().trimEnd('/')
        val prefix = if (base.endsWith("/v1beta")) base else "$base/v1beta"
        val encodedKey = URLEncoder.encode(provider.apiKey.trim(), "UTF-8")
        val endpoint = "$prefix/models/$modelId:generateContent?key=$encodedKey"

        val contents = JSONArray().apply {
            history.filter { it.content.isNotBlank() && !it.isError }.takeLast(12).forEach { msg ->
                put(
                    JSONObject()
                        .put("role", if (msg.role == "user") "user" else "model")
                        .put("parts", JSONArray().put(JSONObject().put("text", msg.content))),
                )
            }
            put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", prompt))),
            )
        }

        val payload = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))),
            )
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("temperature", 0.25))

        val req = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}: ${CommandSafetyValidator.redactSecrets(raw.take(200))}")
            }
            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: error("Gemini response missing candidates")
            val parts = candidates.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            return buildString {
                for (i in 0 until parts.length()) {
                    append(parts.getJSONObject(i).optString("text", ""))
                }
            }.ifBlank { "Completed." }
        }
    }
}
