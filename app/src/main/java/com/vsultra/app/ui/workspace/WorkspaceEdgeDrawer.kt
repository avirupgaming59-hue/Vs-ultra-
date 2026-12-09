package com.vsultra.app.ui.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vsultra.app.R
import com.vsultra.app.core.runtime.LocalWorkspaceServiceState
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.LocalCodeServerSession
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors

@Composable
fun WorkspaceEdgeDrawerOverlay(
    isOpen: Boolean,
    activeMode: WorkspaceHubMode,
    currentUrl: String,
    desktopUserAgent: Boolean,
    showExtraKeys: Boolean,
    serviceState: LocalWorkspaceServiceState,
    codespaces: List<CodespaceRecord>,
    isCodespaceBusy: Boolean,
    codespaceStatusNote: String?,
    isGitHubSignedIn: Boolean = false,
    aiLocalhostSession: LocalCodeServerSession?,
    terminalLines: List<String>,
    activeLocalPorts: List<Int>,
    onOpenChange: (Boolean) -> Unit,
    onSelectMode: (WorkspaceHubMode) -> Unit,
    onToggleDesktopUa: (Boolean) -> Unit,
    onToggleExtraKeys: (Boolean) -> Unit,
    onToggleWakeLock: (Boolean) -> Unit,
    onConnectGitHubPat: (String) -> Unit = {},
    onFetchCodespacesForInput: (String) -> Unit,
    onLaunchCodespace: (CodespaceRecord) -> Unit,
    onOpenOfficialVsCodeWeb: () -> Unit = {},
    onLaunchAiLocalhost: (Int) -> Unit,
    onRunDrawerTerminalCommand: (String) -> Unit,
    onOpenPortInWebView: (Int) -> Unit,
    onReloadWebView: () -> Unit,
    onExitWorkspace: () -> Unit,
) {
    val handleCd = stringResource(R.string.cd_workspace_drawer_handle)

    // Left edge swipe detector strip (thin invisible zone so WebView receives normal touches)
    if (!isOpen) {
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(20.dp)
                    .fillMaxHeight(0.55f)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { _, dragAmount ->
                            if (dragAmount > 14f) onOpenChange(true)
                        }
                    },
            ) {
                // Subtle translucent grab pill on left edge
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 2.dp)
                        .defaultMinSize(minWidth = 14.dp, minHeight = 56.dp)
                        .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
                        .clickable { onOpenChange(true) }
                        .semantics { contentDescription = handleCd }
                        .testTag("workspace_edge_handle"),
                    color = Color(0x99161B22),
                    border = BorderStroke(1.dp, Color(0x664FC1FF)),
                ) {
                    Box(
                        modifier = Modifier.width(10.dp).height(56.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(26.dp)
                                .background(Color(0xCC4FC1FF), RoundedCornerShape(2.dp)),
                        )
                    }
                }
            }

            // Right edge swipe detector strip for two-sided ergonomics
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(18.dp)
                    .fillMaxHeight(0.55f)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { _, dragAmount ->
                            if (dragAmount < -14f) onOpenChange(true)
                        }
                    },
            )
        }
    }

    // Scrim backdrop when drawer open
    AnimatedVisibility(visible = isOpen, enter = fadeIn(), exit = fadeOut()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x99000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onOpenChange(false) },
                ),
        )
    }

    // Swipe-in Side Drawer (left)
    AnimatedVisibility(
        visible = isOpen,
        enter = slideInHorizontally(initialOffsetX = { -it }),
        exit = slideOutHorizontally(targetOffsetX = { -it }),
    ) {
        val extra = LocalVsExtraColors.current
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = 360.dp)
                .fillMaxWidth(0.86f)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { _, dragAmount ->
                        if (dragAmount < -24f) onOpenChange(false)
                    }
                }
                .testTag("workspace_mode_drawer"),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(14.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.title_vscode_workspace_hub),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            currentUrl,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = extra.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { onOpenChange(false) }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close drawer")
                    }
                }

                // Mode Switcher Pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WorkspaceHubMode.entries.take(2).forEach { mode ->
                        FilterChip(
                            selected = activeMode == mode,
                            onClick = { onSelectMode(mode) },
                            label = { Text(mode.label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f).testTag("drawer_mode_${mode.name.lowercase()}"),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WorkspaceHubMode.entries.drop(2).forEach { mode ->
                        FilterChip(
                            selected = activeMode == mode,
                            onClick = { onSelectMode(mode) },
                            label = { Text(mode.label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f).testTag("drawer_mode_${mode.name.lowercase()}"),
                        )
                    }
                }

                HorizontalDivider()

                when (activeMode) {
                    WorkspaceHubMode.GITHUB_CODESPACES -> {
                        var repoInput by remember { mutableStateOf("") }
                        Text("GitHub Codespaces", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = repoInput,
                            onValueChange = { repoInput = it },
                            label = { Text("Repo URL or Codespace URL") },
                            placeholder = { Text("owner/repo or https://github.com/...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("drawer_codespace_repo_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { onFetchCodespacesForInput(repoInput) },
                                enabled = !isCodespaceBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (isCodespaceBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (repoInput.isBlank()) "List Mine" else "Fetch")
                                }
                            }
                        }
                        if (!codespaceStatusNote.isNullOrBlank()) {
                            Text(codespaceStatusNote, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (!isGitHubSignedIn) {
                            var drawerPat by remember { mutableStateOf("") }
                            OutlinedTextField(
                                value = drawerPat,
                                onValueChange = { drawerPat = it },
                                label = { Text("GitHub PAT (ghp_...)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("drawer_github_pat_input"),
                            )
                            OutlinedButton(
                                onClick = {
                                    if (drawerPat.isNotBlank()) {
                                        onConnectGitHubPat(drawerPat.trim())
                                        drawerPat = ""
                                    }
                                },
                                enabled = !isCodespaceBusy && drawerPat.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().testTag("drawer_github_signin_button"),
                            ) {
                                Text("Sign In with GitHub PAT")
                            }
                        } else if (codespaces.isEmpty()) {
                            Text(
                                "No Codespaces loaded yet. Enter a repo URL or tap List Mine.",
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.textMuted,
                            )
                        } else {
                            codespaces.forEach { cs ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(cs.displayName, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${cs.repositoryFullName} • ${cs.branch}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = extra.textMuted,
                                                maxLines = 1,
                                            )
                                            Text(
                                                "State: ${cs.state}${if (cs.lastUsedAt.isNotBlank()) " • Used ${cs.lastUsedAt.take(10)}" else ""}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (cs.state == "Available") extra.success else extra.warning,
                                            )
                                        }
                                        Button(
                                            onClick = { onLaunchCodespace(cs) },
                                            enabled = !isCodespaceBusy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text(if (cs.state == "Available") "Open" else "Start")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    WorkspaceHubMode.AI_LOCALHOST -> {
                        var portInput by remember(aiLocalhostSession?.port) {
                            mutableStateOf((aiLocalhostSession?.port ?: 8080).toString())
                        }
                        Text("AI Localhost (`code-server`)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Allocates a collision-free local port, binds `code-server --auth none --bind-addr 127.0.0.1:<port>`, and keeps LocalWorkspaceService alive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = extra.textMuted,
                        )
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Preferred Localhost Port") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { onLaunchAiLocalhost(portInput.toIntOrNull() ?: 8080) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start & Open Local Official VS Code")
                        }
                        OutlinedButton(
                            onClick = onOpenOfficialVsCodeWeb,
                            modifier = Modifier.fillMaxWidth().testTag("drawer_open_vscode_dev_button"),
                        ) {
                            Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Official vscode.dev (Web)")
                        }
                        aiLocalhostSession?.let { sess ->
                            Text(
                                "Cmd: ${sess.launchCommand}\nQEMU: ${sess.hostFwdSpec}\nListening: ${sess.isCodeServerBinaryRunning}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = extra.textMuted,
                            )
                        }
                    }

                    WorkspaceHubMode.BUILTIN_TERMINAL -> {
                        var cmdInput by remember { mutableStateOf("") }
                        var portInput by remember { mutableStateOf("8080") }
                        Text("Built-in Workspace Shell", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(165.dp),
                            color = extra.terminalBg,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize().padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(terminalLines.takeLast(60)) { line ->
                                    Text(
                                        line,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                        color = Color(0xFFE6EDF3),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = cmdInput,
                                onValueChange = { cmdInput = it },
                                placeholder = { Text("git status, ws-ports, ls...") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    val c = cmdInput.trim()
                                    if (c.isNotEmpty()) {
                                        cmdInput = ""
                                        onRunDrawerTerminalCommand(c)
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run command", modifier = Modifier.size(16.dp))
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = portInput,
                                onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.width(100.dp),
                            )
                            Button(
                                onClick = { onOpenPortInWebView(portInput.toIntOrNull() ?: 8080) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.action_open_vscode_view), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    WorkspaceHubMode.PORT_PREVIEW -> {
                        var previewPortInput by remember {
                            mutableStateOf((activeLocalPorts.firstOrNull() ?: 8080).toString())
                        }
                        Text("Active Port Preview (`127.0.0.1:<port>`)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        if (activeLocalPorts.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                activeLocalPorts.take(4).forEach { p ->
                                    OutlinedButton(
                                        onClick = { onOpenPortInWebView(p) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(":$p", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = previewPortInput,
                                onValueChange = { previewPortInput = it.filter { ch -> ch.isDigit() } },
                                label = { Text("localhost Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { onOpenPortInWebView(previewPortInput.toIntOrNull() ?: 8080) },
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Load")
                            }
                        }
                    }
                }

                HorizontalDivider()

                // Session Controls: Desktop UA, Extra Keys, CPU WakeLock
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Desktop User-Agent", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Forces full desktop VS Code UI on github.dev",
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.textMuted,
                        )
                    }
                    Switch(
                        checked = desktopUserAgent,
                        onCheckedChange = onToggleDesktopUa,
                        modifier = Modifier.testTag("drawer_desktop_ua_switch"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Extra Keys Toolbar", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "ESC, TAB, CTRL, ALT & programming symbols",
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.textMuted,
                        )
                    }
                    Switch(
                        checked = showExtraKeys,
                        onCheckedChange = onToggleExtraKeys,
                        modifier = Modifier.testTag("drawer_extra_keys_switch"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("CPU WakeLock (Background)", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (serviceState.isRunning) {
                                "${serviceState.modeLabel} :${serviceState.activePort} (${serviceState.memorySummary})"
                            } else {
                                "Prevents ColorOS / Doze killing npm or builds"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.textMuted,
                        )
                    }
                    Switch(
                        checked = serviceState.wakeLockHeld,
                        onCheckedChange = onToggleWakeLock,
                        modifier = Modifier.testTag("drawer_wakelock_switch"),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onReloadWebView(); onOpenChange(false) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reload")
                    }
                    Button(
                        onClick = onExitWorkspace,
                        modifier = Modifier.weight(1f).testTag("drawer_exit_workspace_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Exit Hub")
                    }
                }
            }
        }
    }
}
