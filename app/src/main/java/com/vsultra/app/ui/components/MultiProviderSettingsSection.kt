package com.vsultra.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vsultra.app.domain.AiDiscoveryStatus
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.ModelPricingTier
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors

@Composable
fun MultiProviderSettingsCard(
    providers: List<ProviderConfig>,
    analyzedModels: List<AnalyzedModelProfile>,
    discoveryStatus: AiDiscoveryStatus,
    selectedModelId: String,
    onSaveProvider: (ProviderConfig) -> Unit,
    onDiscoverAndAnalyze: () -> Unit,
    onRefreshModelsOnly: () -> Unit,
    onSelectModelId: (String) -> Unit,
) {
    val extra = LocalVsExtraColors.current
    var activeSlot by remember { mutableStateOf(ProviderSlotId.PROVIDER_1) }
    val slotConfig = providers.firstOrNull { it.slot == activeSlot } ?: ProviderConfig(
        slot = activeSlot,
        providerName = activeSlot.displayTitle,
        baseUrl = "",
        apiKey = "",
        apiType = if (activeSlot == ProviderSlotId.PROVIDER_1) ProviderApiType.GEMINI_COMPATIBLE else ProviderApiType.OPENAI_COMPATIBLE,
    )

    var nameInput by remember(activeSlot, slotConfig.providerName) { mutableStateOf(slotConfig.providerName) }
    var urlInput by remember(activeSlot, slotConfig.baseUrl) { mutableStateOf(slotConfig.baseUrl) }
    var keyInput by remember(activeSlot, slotConfig.apiKey) { mutableStateOf(slotConfig.apiKey) }
    var apiType by remember(activeSlot, slotConfig.apiType) { mutableStateOf(slotConfig.apiType) }
    var enabled by remember(activeSlot, slotConfig.enabled) { mutableStateOf(slotConfig.enabled) }
    var revealKey by remember(activeSlot) { mutableStateOf(false) }

    val freeModels = analyzedModels.filter { it.model.pricing == ModelPricingTier.FREE }
    val premiumModels = analyzedModels.filter { it.model.pricing == ModelPricingTier.PREMIUM }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 720.dp)
            .testTag("multi_provider_settings_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Multi-Provider AI Discovery & Smart Router", style = MaterialTheme.typography.titleMedium)
            Text(
                "Configure up to 3 encrypted AI endpoints (EncryptedSharedPreferences), discover OpenAI (/v1/models) or Gemini (/v1beta/models) catalogs, benchmark coding accuracy, and auto-failover on 429/401/5xx.",
                style = MaterialTheme.typography.bodySmall,
                color = extra.textMuted,
            )

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProviderSlotId.entries.forEach { slot ->
                    val cfg = providers.firstOrNull { it.slot == slot }
                    val configuredMark = if (cfg?.isConfigured == true) " ✓" else ""
                    FilterChip(
                        selected = activeSlot == slot,
                        onClick = { activeSlot = slot },
                        label = { Text("${slot.displayTitle}$configuredMark", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("provider_slot_${slot.name.lowercase()}"),
                    )
                }
            }

            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Provider Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("provider_name_input"),
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Base URL (${activeSlot.tokenFormatHint})") },
                placeholder = {
                    Text(
                        if (apiType == ProviderApiType.GEMINI_COMPATIBLE) {
                            "https://generativelanguage.googleapis.com"
                        } else {
                            "https://api.openai.com or https://openrouter.ai/api"
                        },
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("provider_url_input"),
            )

            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                label = { Text("API Key (${activeSlot.tokenFormatHint})") },
                singleLine = true,
                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { revealKey = !revealKey }) {
                        Icon(
                            imageVector = if (revealKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (revealKey) "Hide API key" else "Show API key",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("provider_key_input"),
            )

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProviderApiType.entries.forEach { type ->
                    FilterChip(
                        selected = apiType == type,
                        onClick = { apiType = type },
                        label = { Text(type.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("provider_type_${type.name.lowercase()}"),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Enable ${activeSlot.displayTitle}", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    modifier = Modifier.testTag("provider_enabled_switch"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onSaveProvider(
                            ProviderConfig(
                                slot = activeSlot,
                                providerName = nameInput.trim().ifBlank { activeSlot.displayTitle },
                                baseUrl = urlInput.trim().trimEnd('/'),
                                apiKey = keyInput.trim(),
                                apiType = apiType,
                                enabled = enabled,
                            ),
                        )
                    },
                    modifier = Modifier.testTag("save_provider_button"),
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save ${activeSlot.displayTitle}")
                }
                Button(
                    onClick = onDiscoverAndAnalyze,
                    enabled = !discoveryStatus.isDiscovering && !discoveryStatus.isAnalyzing,
                    modifier = Modifier.weight(1f).testTag("discover_analyze_models_button"),
                ) {
                    if (discoveryStatus.isDiscovering || discoveryStatus.isAnalyzing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Discover & Analyze Models", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    discoveryStatus.summaryText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onRefreshModelsOnly,
                    enabled = !discoveryStatus.isDiscovering,
                    modifier = Modifier.testTag("refresh_models_button"),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh Models")
                }
            }

            if (discoveryStatus.providerErrors.isNotEmpty()) {
                discoveryStatus.providerErrors.forEach { (slot, err) ->
                    Text(
                        "${slot.displayTitle}: $err",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (analyzedModels.isNotEmpty()) {
                HorizontalDivider()
                if (freeModels.isNotEmpty()) {
                    Text(
                        "Free Models (${freeModels.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = extra.success,
                    )
                    freeModels.forEach { profile ->
                        AnalyzedModelRow(
                            profile = profile,
                            selected = selectedModelId == profile.model.id,
                            onSelect = { onSelectModelId(profile.model.id) },
                        )
                    }
                }
                if (premiumModels.isNotEmpty()) {
                    Text(
                        "Premium Models (${premiumModels.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    premiumModels.forEach { profile ->
                        AnalyzedModelRow(
                            profile = profile,
                            selected = selectedModelId == profile.model.id,
                            onSelect = { onSelectModelId(profile.model.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyzedModelRow(
    profile: AnalyzedModelProfile,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val extra = LocalVsExtraColors.current
    val m = profile.model
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("analyzed_model_${m.id}"),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
        ),
        onClick = onSelect,
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    m.id,
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = JetBrainsMonoFamily),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${m.providerSlot.displayTitle} • Role: ${profile.strength.label} • Ctx: ${m.contextWindow / 1000}k • ${profile.latencyMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = extra.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Modalities: ${m.modalities.joinToString(", ")} • Tools: ${profile.supportsToolCalling}",
                    style = MaterialTheme.typography.labelSmall,
                    color = extra.textMuted,
                    maxLines = 1,
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (m.pricing == ModelPricingTier.FREE) {
                    extra.success.copy(alpha = 0.18f)
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
            ) {
                Text(
                    m.pricing.label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (m.pricing == ModelPricingTier.FREE) extra.success else MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}
