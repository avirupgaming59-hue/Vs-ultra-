package com.vsultra.app.core.ai

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Encrypted storage for the 3 multi-provider AI configurations (`PROVIDER_1`, `PROVIDER_2`, `PROVIDER_3`).
 * Never hardcodes raw API keys; reads encrypted user preferences or optional BuildConfig defaults.
 */
class ProviderConfigStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = createSecurePrefs(appContext)

    private val _providers = MutableStateFlow(loadAllInternal())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    fun getAllProviders(): List<ProviderConfig> = _providers.value

    fun getEnabledConfiguredProviders(): List<ProviderConfig> =
        _providers.value.filter { it.isConfigured }

    fun getProvider(slot: ProviderSlotId): ProviderConfig =
        _providers.value.firstOrNull { it.slot == slot } ?: defaultConfigFor(slot)

    fun saveProvider(config: ProviderConfig) {
        val clean = config.copy(
            providerName = config.providerName.trim().ifBlank { config.slot.displayTitle },
            baseUrl = config.baseUrl.trim().trimEnd('/'),
            apiKey = config.apiKey.trim(),
        )
        prefs.edit()
            .putString(keyFor(clean.slot, "name"), clean.providerName)
            .putString(keyFor(clean.slot, "url"), clean.baseUrl)
            .putString(keyFor(clean.slot, "key"), clean.apiKey)
            .putString(keyFor(clean.slot, "type"), clean.apiType.name)
            .putBoolean(keyFor(clean.slot, "enabled"), clean.enabled)
            .apply()
        _providers.value = loadAllInternal()
    }

    fun clearProviderKey(slot: ProviderSlotId) {
        prefs.edit()
            .remove(keyFor(slot, "key"))
            .apply()
        _providers.value = loadAllInternal()
    }

    private fun loadAllInternal(): List<ProviderConfig> =
        ProviderSlotId.entries.map { slot ->
            val def = defaultConfigFor(slot)
            val savedName = prefs.getString(keyFor(slot, "name"), null)?.takeIf { it.isNotBlank() } ?: def.providerName
            val savedUrl = prefs.getString(keyFor(slot, "url"), null)?.takeIf { it.isNotBlank() } ?: def.baseUrl
            val savedKey = prefs.getString(keyFor(slot, "key"), null)?.takeIf { it.isNotBlank() } ?: def.apiKey
            val savedType = prefs.getString(keyFor(slot, "type"), null)
                ?.let { raw -> runCatching { ProviderApiType.valueOf(raw) }.getOrNull() }
                ?: def.apiType
            val enabled = if (prefs.contains(keyFor(slot, "enabled"))) {
                prefs.getBoolean(keyFor(slot, "enabled"), true)
            } else {
                def.enabled
            }
            ProviderConfig(
                slot = slot,
                providerName = savedName,
                baseUrl = savedUrl.trimEnd('/'),
                apiKey = savedKey,
                apiType = savedType,
                enabled = enabled,
            )
        }

    private fun defaultConfigFor(slot: ProviderSlotId): ProviderConfig {
        val defaultApiType = when (slot) {
            ProviderSlotId.PROVIDER_1 -> ProviderApiType.GEMINI_COMPATIBLE
            ProviderSlotId.PROVIDER_2, ProviderSlotId.PROVIDER_3 -> ProviderApiType.OPENAI_COMPATIBLE
        }
        val optionalBuildUrl = readOptionalBuildConfigString("${slot.name}_BASE_URL")
        val optionalBuildKey = readOptionalBuildConfigString("${slot.name}_API_KEY")
        return ProviderConfig(
            slot = slot,
            providerName = when (slot) {
                ProviderSlotId.PROVIDER_1 -> "Provider 1 (AQ / Gemini-Compatible)"
                ProviderSlotId.PROVIDER_2 -> "Provider 2 (sk-master-pool / OpenAI)"
                ProviderSlotId.PROVIDER_3 -> "Provider 3 (sk-xt / OpenAI)"
            },
            baseUrl = optionalBuildUrl,
            apiKey = optionalBuildKey,
            apiType = defaultApiType,
            enabled = true,
        )
    }

    private fun readOptionalBuildConfigString(fieldName: String): String = runCatching {
        val clazz = Class.forName("${appContext.packageName}.BuildConfig")
        (clazz.getField(fieldName).get(null) as? String)?.trim().orEmpty()
    }.getOrDefault("")

    private fun keyFor(slot: ProviderSlotId, suffix: String): String = "${slot.name.lowercase()}_$suffix"

    private fun createSecurePrefs(context: Context): SharedPreferences {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            return context.getSharedPreferences("vsultra_provider_configs_test", Context.MODE_PRIVATE)
        }
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "vsultra_provider_configs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            throw SecurityException("Encrypted provider storage unavailable: ${e.message}", e)
        }
    }
}
