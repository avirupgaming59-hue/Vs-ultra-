package com.vsultra.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vsultra.app.R
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.TerminalEnvironment
import com.vsultra.app.domain.TerminalSessionState
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.ui.workspace.VsCodeWorkspaceActivity
import com.vsultra.app.viewmodel.VsUltraViewModel

@Composable
fun UserTerminalScreen(
    viewModel: VsUltraViewModel,
    sessions: List<TerminalSessionState>,
    activeSessionId: String,
    serverStatuses: Map<Int, LocalServerStatus>,
    onFixWithAi: () -> Unit = {},
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val serviceState by viewModel.localWorkspaceServiceState.collectAsStateWithLifecycle()
    val currentSession = sessions.firstOrNull { it.id == activeSessionId } ?: sessions.firstOrNull()
    var commandInput by remember { mutableStateOf("") }
    var targetPortInput by remember { mutableStateOf("8080") }
    var selectedEnv by remember { mutableStateOf(TerminalEnvironment.USER_SHELL) }
    var showLogsOnly by remember { mutableStateOf(false) }

    val quickCommands = listOf("ws-info", "ws-ports", "ws-files", "ls -la", "uname -a", "df -h .")

    Column(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sessions.forEach { session ->
                FilterChip(
                    selected = session.id == activeSessionId && !showLogsOnly,
                    onClick = { showLogsOnly = false; viewModel.selectTerminalTab(session.id) },
                    label = { Text(session.title) },
                    trailingIcon = if (sessions.size > 1) {
                        {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "Close tab",
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    } else null,
                )
                if (sessions.size > 1 && session.id == activeSessionId) {
                    IconButton(onClick = { viewModel.closeTerminalTab(session.id) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close ${session.title}", modifier = Modifier.size(14.dp))
                    }
                }
            }
            IconButton(onClick = { viewModel.addTerminalTab(selectedEnv) }) {
                Icon(Icons.Rounded.Add, contentDescription = "New terminal tab")
            }
            FilterChip(
                selected = showLogsOnly,
                onClick = { showLogsOnly = !showLogsOnly },
                label = { Text("Runtime Logs (${serverStatuses.size})") },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TerminalEnvironment.entries.forEach { env ->
                FilterChip(
                    selected = selectedEnv == env,
                    onClick = { selectedEnv = env },
                    label = { Text(env.label, style = MaterialTheme.typography.labelSmall) },
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(extra.terminalBg, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showLogsOnly) {
                val allLogs = serverStatuses.values.flatMap { srv ->
                    srv.logs.map { "[port:${srv.port}] $it" }
                }
                if (allLogs.isEmpty()) {
                    item {
                        Text("No active loopback server logs yet.", fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelMedium, color = extra.textMuted)
                    }
                } else {
                    items(allLogs) { logLine ->
                        Text(logLine, fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            } else if (currentSession != null) {
                items(currentSession.lines, key = { it.id }) { line ->
                    Text(
                        text = line.text,
                        fontFamily = JetBrainsMonoFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (line.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            quickCommands.forEach { cmd ->
                AssistChip(
                    onClick = { viewModel.runTerminalCommand(cmd, selectedEnv) },
                    label = { Text(cmd, style = MaterialTheme.typography.labelSmall) },
                )
            }
            FilterChip(
                selected = settings.cpuWakeLockEnabled || serviceState.wakeLockHeld,
                onClick = { viewModel.setCpuWakeLockEnabled(!settings.cpuWakeLockEnabled) },
                label = {
                    Text(
                        if (serviceState.wakeLockHeld) "WakeLock ON" else "WakeLock",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
            if (currentSession != null) {
                AssistChip(
                    onClick = {
                        viewModel.fixTerminalErrorsWithAi(currentSession)
                        onFixWithAi()
                    },
                    leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text("Fix with AI", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("terminal_fix_with_ai_chip"),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = targetPortInput,
                onValueChange = { targetPortInput = it.filter { ch -> ch.isDigit() } },
                label = { Text("Port") },
                singleLine = true,
                modifier = Modifier.width(96.dp).testTag("terminal_vscode_port_input"),
            )
            Button(
                onClick = {
                    val chosenPort = targetPortInput.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 8080
                    viewModel.launchLocalCodeServerWorkspace(chosenPort, WorkspaceHubMode.BUILTIN_TERMINAL) { session ->
                        context.startActivity(
                            VsCodeWorkspaceActivity.createIntent(
                                context = context,
                                url = session.workbenchUrl,
                                mode = WorkspaceHubMode.BUILTIN_TERMINAL,
                                workspaceSlug = session.workspaceSlug,
                                title = "Terminal :${session.port}",
                                desktopUserAgent = settings.desktopUserAgentEnabled,
                                localHttpReady = session.httpReady,
                                startupDiagnostics = session.startupDiagnostics,
                                launchCommand = session.launchCommand,
                                fallbackPreviewUrl = session.fallbackPreviewUrl,
                            ),
                        )
                    }
                },
                modifier = Modifier.weight(1f).testTag("open_vscode_view_button"),
            ) {
                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_open_vscode_view))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = commandInput,
                onValueChange = { commandInput = it },
                placeholder = { Text("Enter sh or ws-* command...") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("terminal_command_input"),
            )
            Button(
                onClick = {
                    val cmd = commandInput.trim()
                    if (cmd.isNotEmpty()) {
                        commandInput = ""
                        viewModel.runTerminalCommand(cmd, selectedEnv)
                    }
                },
                modifier = Modifier.testTag("terminal_run_button"),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run command", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Run")
            }
        }
    }
}
