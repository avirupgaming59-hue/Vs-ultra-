package com.vsultra.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vsultra.app.R
import com.vsultra.app.domain.AppSettingsState
import com.vsultra.app.domain.BackupPackageSummary
import com.vsultra.app.domain.CloudBackupManifestDoc
import com.vsultra.app.domain.FirebaseAvailabilityState
import com.vsultra.app.domain.OwnerRoleState
import com.vsultra.app.domain.RestoreConflictPolicy
import com.vsultra.app.ui.components.CompactGoogleLogoSignInButton
import com.vsultra.app.ui.components.MultiProviderSettingsCard
import com.vsultra.app.ui.theme.ThemePreset
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.viewmodel.VsUltraViewModel

@Composable
fun SettingsScreen(
    viewModel: VsUltraViewModel,
    settings: AppSettingsState,
    ownerState: OwnerRoleState,
    backups: List<BackupPackageSummary>,
    cloudManifests: List<CloudBackupManifestDoc> = emptyList(),
    firebaseAvailability: FirebaseAvailabilityState = FirebaseAvailabilityState.AVAILABLE,
    onOpenKnowledgeHub: () -> Unit = {},
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current
    val providerConfigs by viewModel.providerConfigs.collectAsStateWithLifecycle()
    val analyzedModels by viewModel.analyzedModels.collectAsStateWithLifecycle()
    val aiDiscoveryStatus by viewModel.aiDiscoveryStatus.collectAsStateWithLifecycle()
    val brainSyncStatus by viewModel.brainSyncStatus.collectAsStateWithLifecycle()

    var showOwnerSetupDialog by remember { mutableStateOf(false) }
    var showBackupChoiceDialog by remember { mutableStateOf(false) }
    var showOwnerInternalCodeDialog by remember { mutableStateOf(false) }
    var showPinSetupDialog by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<BackupPackageSummary?>(null) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.setForegroundKeepAlive(granted)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("settings_lazy_column"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 1. Google Account Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Account & Identity", style = MaterialTheme.typography.titleMedium)
                    if (firebaseAvailability != FirebaseAvailabilityState.AVAILABLE) {
                        Text(
                            "Cloud Status: ${firebaseAvailability.label}. Local workspaces, terminal, and offline AI remain fully functional.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.warning,
                        )
                    }
                    Text(
                        if (ownerState.isSignedIn) "Signed in: ${ownerState.email.ifBlank { "Google Account" }}"
                        else "Not signed in (Running in Local Mode)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        if (ownerState.isVerifiedOwner) "Role: Verified Owner (Authorized for Protected Internal Backup)"
                        else if (ownerState.isSignedIn) "Role: Standard User (Protected Internal VS Code data excluded & blocked)"
                        else "Optional: Sign in from top-right corner or below for Cloud Sync & Owner Vault.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ownerState.isVerifiedOwner) extra.success else extra.textMuted,
                    )
                    CompactGoogleLogoSignInButton(
                        isSignedIn = ownerState.isSignedIn,
                        email = ownerState.email,
                        onAuthSuccess = { viewModel.onAuthUserChanged() },
                        onAuthError = { msg -> viewModel.pushNotification("error", "Sign-In Error", msg) },
                        onSignOut = { viewModel.onAuthUserChanged() },
                    )
                }
            }
        }

        // 2. Owner Security Code Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Owner Security Code Vault", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Uses PBKDF2-HMAC-SHA256 (100k iterations) + AES-256-GCM authenticated encryption. Security Code is never logged, shared with AI, or trusted from client booleans.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.textMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ownerState.isVerifiedOwner) {
                            Button(
                                onClick = { showOwnerSetupDialog = true },
                                modifier = Modifier.testTag("configure_security_code_button"),
                            ) {
                                Text(if (ownerState.isSecurityCodeConfigured) "Rotate Security Code" else "Set Security Code")
                            }
                            if (ownerState.isSessionUnlocked) {
                                OutlinedButton(onClick = { viewModel.lockOwnerSession() }) { Text("Lock Session") }
                            }
                        } else {
                            Text(
                                "Standard users cannot enroll Owner Security Codes.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        // 3. Separated Backup & Restore Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Separated Backup & Restore", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Ordinary backups package ONLY user-facing workspaces and exclude internal/, node_modules, caches, and .env.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.textMuted,
                    )
                    if (cloudManifests.isNotEmpty()) {
                        Text("Cloud Synced Manifests: ${cloudManifests.size}", style = MaterialTheme.typography.labelSmall, color = extra.success)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (ownerState.isVerifiedOwner) showBackupChoiceDialog = true
                                else viewModel.createOrdinaryBackup()
                            },
                            modifier = Modifier.testTag("create_backup_button"),
                        ) { Text("Create Backup") }
                    }
                }
            }
        }

        if (backups.isNotEmpty()) {
            items(backups, key = { it.packageId }) { item ->
                Card(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.packageId, style = MaterialTheme.typography.labelLarge)
                            Text(
                                "${item.note}\nSHA-256: ${item.sha256Checksum.take(16)}...",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                        }
                        OutlinedButton(onClick = { restoreTarget = item }) {
                            Text("Restore")
                        }
                    }
                }
            }
        }

        // 4. Theme & Runtime Settings
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Theme Presets", style = MaterialTheme.typography.titleMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ThemePreset.entries) { preset ->
                            FilterChip(
                                selected = settings.themePreset == preset,
                                onClick = { viewModel.setThemePreset(preset) },
                                label = { Text(preset.label) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Foreground Server Keep-Alive", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Starts dataSync ForegroundService notification (Android OS may still reclaim under extreme memory pressure).",
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.textMuted,
                            )
                        }
                        Switch(
                            checked = settings.foregroundKeepAliveEnabled,
                            onCheckedChange = { want ->
                                if (want && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.setForegroundKeepAlive(want)
                                }
                            },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Privacy Shield (FLAG_SECURE)", style = MaterialTheme.typography.bodyLarge)
                            Text("Blocks screenshots & app-switcher thumbnails.", style = MaterialTheme.typography.bodySmall, color = extra.textMuted)
                        }
                        Switch(checked = settings.privacyShieldEnabled, onCheckedChange = { viewModel.setPrivacyShieldEnabled(it) })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("App Lock Screen", style = MaterialTheme.typography.bodyLarge)
                            Text("Locks workspace behind quick unlock screen on startup.", style = MaterialTheme.typography.bodySmall, color = extra.textMuted)
                        }
                        Switch(
                            checked = settings.pinLockEnabled,
                            onCheckedChange = { want ->
                                if (want && !settings.isPinConfigured) showPinSetupDialog = true
                                else viewModel.setPinLockEnabled(want)
                            },
                        )
                    }
                }
            }
        }

        // 5. Multi-Provider AI Discovery & Smart Router
        item {
            MultiProviderSettingsCard(
                providers = providerConfigs,
                analyzedModels = analyzedModels,
                discoveryStatus = aiDiscoveryStatus,
                selectedModelId = settings.selectedModelId,
                onSaveProvider = { viewModel.saveProviderConfig(it) },
                onDiscoverAndAnalyze = { viewModel.discoverAndAnalyzeModels(runLiveProbes = true) },
                onRefreshModelsOnly = { viewModel.refreshDiscoveredModelsOnly() },
                onSelectModelId = { modelId ->
                    viewModel.setSelectedModel(modelId)
                    viewModel.pushNotification("success", "Model Selected", "Active AI model set to $modelId")
                },
            )
        }

        // 6. Unified GitHub Knowledge Brain & Security Skills
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.title_knowledge_hub), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${stringResource(R.string.badge_online_offline_synced)} • ${brainSyncStatus.totalSeedRepos + brainSyncStatus.customReposCount} repos, ${brainSyncStatus.languageProfilesCount} languages, ${brainSyncStatus.distilledSkillsCount} skills (Hash ${brainSyncStatus.onlineOfflineParityHash.ifBlank { "ready" }})",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.success,
                    )
                    Button(
                        onClick = onOpenKnowledgeHub,
                        modifier = Modifier.testTag("open_knowledge_hub_settings_btn"),
                    ) {
                        Text("Open Knowledge & Audit Hub")
                    }
                }
            }
        }
    }

    if (showOwnerSetupDialog) {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showOwnerSetupDialog = false },
            title = { Text("Enroll Owner Security Code") },
            text = {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("Security Code (min 8 characters)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.enrollOwnerSecurityCode(code)
                    code = ""
                    showOwnerSetupDialog = false
                }) { Text("Save Vault") }
            },
            dismissButton = { OutlinedButton(onClick = { showOwnerSetupDialog = false }) { Text("Cancel") } },
        )
    }

    if (showBackupChoiceDialog) {
        AlertDialog(
            onDismissRequest = { showBackupChoiceDialog = false },
            title = { Text(stringResource(R.string.backup_owner_prompt_title)) },
            text = { Text(stringResource(R.string.backup_owner_prompt_question)) },
            confirmButton = {
                Button(onClick = {
                    showBackupChoiceDialog = false
                    showOwnerInternalCodeDialog = true
                }) { Text("Include Encrypted Internal") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showBackupChoiceDialog = false
                    viewModel.createOrdinaryBackup()
                }) { Text("Ordinary Only") }
            },
        )
    }

    if (showOwnerInternalCodeDialog) {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showOwnerInternalCodeDialog = false },
            title = { Text("Verify Owner Security Code") },
            text = {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("Owner Security Code") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createOwnerInternalBackup(code)
                    code = ""
                    showOwnerInternalCodeDialog = false
                }) { Text("Encrypt & Backup") }
            },
            dismissButton = { OutlinedButton(onClick = { showOwnerInternalCodeDialog = false }) { Text("Cancel") } },
        )
    }

    if (showPinSetupDialog) {
        var pinInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPinSetupDialog = false },
            title = { Text("Set App Lock PIN") },
            text = {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it },
                    label = { Text("PIN (min 4 characters)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pinInput.length >= 4) {
                            viewModel.enrollAppPin(pinInput)
                            pinInput = ""
                            showPinSetupDialog = false
                        }
                    },
                    enabled = pinInput.length >= 4,
                ) { Text("Enable Lock") }
            },
            dismissButton = { OutlinedButton(onClick = { showPinSetupDialog = false }) { Text("Cancel") } },
        )
    }

    restoreTarget?.let { target ->
        var policy by remember { mutableStateOf(RestoreConflictPolicy.KEEP_EXISTING) }
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { restoreTarget = null },
            title = { Text("Restore ${target.packageId}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose file conflict resolution policy:", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RestoreConflictPolicy.entries.forEach { p ->
                            FilterChip(
                                selected = policy == p,
                                onClick = { policy = p },
                                label = { Text(p.label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    if (target.isOwnerEncryptedInternal) {
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it },
                            label = { Text("Owner Security Code") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.restoreBackup(target, policy, if (target.isOwnerEncryptedInternal) code else null)
                    code = ""
                    restoreTarget = null
                }) { Text("Restore") }
            },
            dismissButton = { OutlinedButton(onClick = { restoreTarget = null }) { Text("Cancel") } },
        )
    }
}
