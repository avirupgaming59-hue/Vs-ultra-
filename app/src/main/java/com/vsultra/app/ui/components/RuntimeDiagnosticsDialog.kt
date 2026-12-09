package com.vsultra.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.LinearProgressIndicator
import com.vsultra.app.R
import com.vsultra.app.core.runtime.OfficialRuntimeInstallState
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkbenchLaunchVerification
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors

@Composable
fun RuntimeDiagnosticsDialog(
    verification: WorkbenchLaunchVerification,
    devPreviewUrl: String?,
    officialInstallState: OfficialRuntimeInstallState? = null,
    onInstallOfficialVsCode: (String?) -> Unit = {},
    onDismiss: () -> Unit,
    onRetry: (ServerProfile) -> Unit,
    onSaveRemoteEndpoint: (profileId: String, url: String, remoteFolder: String) -> Unit,
    onOpenAccountHub: () -> Unit,
    onLaunchTermux: () -> Unit,
    onOpenDevPreview: (String) -> Unit,
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current
    var remoteUrl by remember(verification.profile.id, verification.targetWorkbenchUrl) {
        mutableStateOf(verification.profile.url)
    }
    var remoteFolder by remember(verification.profile.id, verification.profile.remoteFolderPath) {
        mutableStateOf(verification.profile.remoteFolderPath)
    }
    var showLogs by remember { mutableStateOf(false) }

    val stateColor = when (verification.state) {
        RuntimeLifecycleState.READY -> extra.success
        RuntimeLifecycleState.RUNNING, RuntimeLifecycleState.STARTING -> MaterialTheme.colorScheme.primary
        RuntimeLifecycleState.AUTHENTICATION_REQUIRED -> extra.warning
        RuntimeLifecycleState.RUNTIME_MISSING,
        RuntimeLifecycleState.UNREACHABLE,
        RuntimeLifecycleState.CRASHED -> MaterialTheme.colorScheme.error
    }

    val stateIcon = when (verification.state) {
        RuntimeLifecycleState.READY -> Icons.Rounded.CheckCircle
        RuntimeLifecycleState.STARTING, RuntimeLifecycleState.RUNNING -> Icons.Rounded.HourglassTop
        RuntimeLifecycleState.AUTHENTICATION_REQUIRED -> Icons.Rounded.Lock
        RuntimeLifecycleState.RUNTIME_MISSING, RuntimeLifecycleState.UNREACHABLE -> Icons.Rounded.WarningAmber
        RuntimeLifecycleState.CRASHED -> Icons.Rounded.ErrorOutline
    }

    val termuxCmd = "code-server --bind-addr 127.0.0.1:8080 --auth none ${verification.workspaceDirPath}"

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("runtime_diagnostics_dialog"),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(stateIcon, contentDescription = null, tint = stateColor, modifier = Modifier.size(22.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.title_runtime_diagnostics), style = MaterialTheme.typography.titleMedium)
                    Text(
                        verification.state.label.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = stateColor,
                        modifier = Modifier.testTag("runtime_state_badge"),
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = stateColor.copy(alpha = 0.1f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, stateColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                ) {
                    Text(
                        text = verification.summaryMessage,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                    )
                }

                // Runtime & Port Separation Telemetry
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Isolated Runtime Telemetry", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    TelemetryLine("Workspace ID", verification.workspaceId)
                    TelemetryLine("Directory", verification.workspaceDirPath)
                    TelemetryLine(
                        "Workbench Target",
                        verification.targetWorkbenchUrl.ifBlank { "Not configured" },
                    )
                    TelemetryLine(
                        "Workspace API",
                        if (verification.apiPort > 0) ":${verification.apiPort} (${if (verification.apiHealthy) "HEALTHY" else "ERROR"})" else "Offline",
                    )
                    TelemetryLine(
                        "Project Dev Server",
                        if (verification.devServerPort > 0) ":${verification.devServerPort} (${if (verification.devServerHealthy) "HEALTHY" else "STOPPED"})" else "Not started",
                    )
                    TelemetryLine(
                        "Gateway Proxy",
                        if (verification.gatewayPort > 0) ":${verification.gatewayPort}" else "Inactive",
                    )
                }

                if (verification.remediationSteps.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("How to Fix", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        verification.remediationSteps.forEachIndexed { idx, step ->
                            Text(
                                "${idx + 1}. $step",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (verification.profile.workbenchKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE ||
                    (verification.state == RuntimeLifecycleState.RUNTIME_MISSING &&
                        verification.profile.workbenchKind != WorkbenchKind.GITHUB_CODESPACES)
                ) {
                    HorizontalDivider()
                    Text(
                        "Official Microsoft VS Code CLI (`code serve-web`)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    when (val st = officialInstallState) {
                        is OfficialRuntimeInstallState.Downloading -> {
                            Text(
                                "Downloading official binary... ${st.progressPct}% (${st.downloadedBytes / 1024} KB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            LinearProgressIndicator(
                                progress = { (st.progressPct.coerceIn(0, 100)) / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        is OfficialRuntimeInstallState.Extracting -> {
                            Text(st.message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        is OfficialRuntimeInstallState.Installed -> {
                            Text(
                                "Installed `${st.binaryKind}` (${st.sizeBytes / 1024} KB). Tap Retry to start `serve-web`.",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.success,
                            )
                        }
                        is OfficialRuntimeInstallState.Failed -> {
                            Text(st.message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                        else -> Unit
                    }
                    Button(
                        onClick = { onInstallOfficialVsCode(null) },
                        enabled = officialInstallState !is OfficialRuntimeInstallState.Downloading &&
                            officialInstallState !is OfficialRuntimeInstallState.Extracting,
                        modifier = Modifier.fillMaxWidth().testTag("diag_install_official_vscode_button"),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (officialInstallState is OfficialRuntimeInstallState.Installed) {
                                "Reinstall Official VS Code CLI"
                            } else {
                                "Install Official VS Code CLI"
                            },
                        )
                    }
                }

                if (verification.state == RuntimeLifecycleState.AUTHENTICATION_REQUIRED &&
                    verification.profile.workbenchKind == WorkbenchKind.GITHUB_CODESPACES
                ) {
                    Button(
                        onClick = onOpenAccountHub,
                        modifier = Modifier.fillMaxWidth().testTag("diag_open_github_login_button"),
                    ) {
                        Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sign In to GitHub Account")
                    }
                }

                HorizontalDivider()

                // Primary option: Configure genuine remote code-server / OpenVSCode URL
                Text(
                    "Connect Remote code-server / OpenVSCode Server (Primary)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = remoteUrl,
                    onValueChange = { remoteUrl = it },
                    label = { Text("Remote Workbench URL (https:// or http://)") },
                    placeholder = { Text("https://code.example.com or http://192.168.1.20:8080") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("diag_remote_url_input"),
                )
                OutlinedTextField(
                    value = remoteFolder,
                    onValueChange = { remoteFolder = it },
                    label = { Text("Remote Folder Path (optional)") },
                    placeholder = { Text("/home/coder/project") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onSaveRemoteEndpoint(verification.profile.id, remoteUrl, remoteFolder) },
                        enabled = remoteUrl.isNotBlank(),
                        modifier = Modifier.weight(1f).testTag("diag_save_remote_button"),
                    ) {
                        Text(stringResource(R.string.action_save_workbench_url))
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Termux code-server command", termuxCmd))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Termux")
                    }
                }

                if (verification.profile.workbenchKind == WorkbenchKind.TERMUX_CODE_SERVER) {
                    OutlinedButton(
                        onClick = onLaunchTermux,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send RUN_COMMAND to Termux")
                    }
                }

                if (verification.devServerHealthy && verification.devServerPort > 0 && !devPreviewUrl.isNullOrBlank()) {
                    HorizontalDivider()
                    Text(
                        "Project Dev Server is running on :${verification.devServerPort} (isolated from VS Code Workbench).",
                        style = MaterialTheme.typography.labelSmall,
                        color = extra.textMuted,
                    )
                    OutlinedButton(
                        onClick = { onOpenDevPreview(devPreviewUrl) },
                        modifier = Modifier.fillMaxWidth().testTag("diag_open_preview_button"),
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_open_dev_preview))
                    }
                }

                if (verification.diagnosticLogs.isNotEmpty()) {
                    TextButton(onClick = { showLogs = !showLogs }) {
                        Icon(
                            if (showLogs) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (showLogs) "Hide Runtime Logs" else "Show Runtime Logs (${verification.diagnosticLogs.size})")
                    }
                    AnimatedVisibility(visible = showLogs) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.background)
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            verification.diagnosticLogs.forEach { log ->
                                Text(
                                    log,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val updated = if (remoteUrl.trim() != verification.profile.url || remoteFolder.trim() != verification.profile.remoteFolderPath) {
                        verification.profile.copy(
                            url = remoteUrl.trim(),
                            remoteFolderPath = remoteFolder.trim(),
                        )
                    } else {
                        verification.profile
                    }
                    onRetry(updated)
                },
                modifier = Modifier.testTag("diag_retry_button"),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_retry_verification))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

@Composable
private fun TelemetryLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
        )
    }
}
