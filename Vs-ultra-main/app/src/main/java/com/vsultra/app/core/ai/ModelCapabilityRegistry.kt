package com.vsultra.app.core.ai

import com.vsultra.app.domain.ModelCapability

object ModelCapabilityRegistry {
    val models: List<ModelCapability> = listOf(
        ModelCapability(
            id = "auto-router",
            provider = "VS Ultra Smart Router",
            displayName = "Auto (Flash/Pro)",
            supportsStreaming = true,
            supportsStructuredJson = true,
            supportsToolCalling = true,
            contextWindowTokens = 1_048_576,
            isOfflineCapable = false,
        ),
        ModelCapability(
            id = "gemini-2.5-pro",
            provider = "Firebase AI Logic (Google AI)",
            displayName = "Gemini 2.5 Pro",
            supportsStreaming = true,
            supportsStructuredJson = true,
            supportsToolCalling = true,
            contextWindowTokens = 1_048_576,
            isOfflineCapable = false,
        ),
        ModelCapability(
            id = "gemini-2.5-flash",
            provider = "Firebase AI Logic (Google AI)",
            displayName = "Gemini 2.5 Flash",
            supportsStreaming = true,
            supportsStructuredJson = true,
            supportsToolCalling = true,
            contextWindowTokens = 1_048_576,
            isOfflineCapable = false,
        ),
        ModelCapability(
            id = "gemini-2.5-flash-lite",
            provider = "Firebase AI Logic (Google AI)",
            displayName = "Gemini 2.5 Flash-Lite",
            supportsStreaming = true,
            supportsStructuredJson = true,
            supportsToolCalling = false,
            contextWindowTokens = 1_048_576,
            isOfflineCapable = false,
        ),
        ModelCapability(
            id = "custom-byok",
            provider = "BYOK / OpenAI-Compatible (OpenRouter, Ollama, Termux LLM)",
            displayName = "Custom / Local LLM",
            supportsStreaming = true,
            supportsStructuredJson = true,
            supportsToolCalling = true,
            contextWindowTokens = 200_000,
            isOfflineCapable = true,
        ),
        ModelCapability(
            id = "offline-assistant",
            provider = "VS Ultra On-Device Determinism",
            displayName = "Offline Workspace Assistant",
            supportsStreaming = false,
            supportsStructuredJson = true,
            supportsToolCalling = true,
            contextWindowTokens = 65_536,
            isOfflineCapable = true,
        ),
    )

    fun find(modelId: String): ModelCapability =
        models.firstOrNull { it.id == modelId } ?: models.first()
}
