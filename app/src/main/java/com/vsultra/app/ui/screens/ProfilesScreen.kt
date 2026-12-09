package com.vsultra.app.ui.screens

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.LinearProgressIndicator
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vsultra.app.R
import com.vsultra.app.core.github.DeviceCodePrompt
import com.vsultra.app.core.runtime.OfficialRuntimeInstallState
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.LocalhostRuntimeKind
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.RuntimeRegistryEntry
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.ui.workspace.VsCodeWorkspaceActivity
import com.vsultra.app.viewmodel.VsUltraViewModel

@Composable
fun ProfilesScreen(
    viewModel: VsUltraViewModel,
    profiles: List<ServerProfile>,
    activeProfileId: String,
    serverStatuses: Map<Int, LocalServerStatus>,
    runtimeRegistryEntries: List<RuntimeRegistryEntry>,
    isVerifyingLaunch: Boolean,
    codespaces: List<CodespaceRecord>,
    gitHubUsername: String,
    onLaunchWorkspace: (profile: ServerProfile, overrideUrl: String?) -> Unit,
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current
    val active = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()
    val officialInstallState by viewModel.officialInstallState.collectAsStateWithLifecycle()
    val deviceCodePrompt by viewModel.deviceCodePrompt.collectAsStateWithLifecycle()

    var showNewLocalhostDialog by remember { mutableStateOf(false) }
    var showAddProfileDialog by remember { mutableStateOf(false) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var repoOrCodespaceInput by remember { mutableStateOf("") }
    var pendingRepoInputAfterAuth by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("profiles_lazy_column"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_workspace_hero),
                            contentDescription = stringResource(R.string.cd_workspace_hero),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                active.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${active.workbenchKind.label} • ${active.url.ifBlank { "No remote URL set" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "State: ${active.runtimeState.label} | WS: ${active.workspaceId} | API :${active.apiPort} | Dev :${active.localhostPort}",
                                style = MaterialTheme.typography.labelSmall,
                                color = stateTintColor(active.runtimeState),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                viewModel.launchProfileTruthfully(
                                    profile = active,
                                    onAuthRequired = { showGitHubDialog = true },
                                ) { verification ->
                                    onLaunchWorkspace(verification.profile, verification.targetWorkbenchUrl)
                                }
                            },
                            enabled = !isVerifyingLaunch,
                            modifier = Modifier.weight(1f).testTag("launch_in_app_button"),
                        ) {
                            if (isVerifyingLaunch) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Verifying...")
                            } else {
                                Icon(Icons.Rounded.RocketLaunch, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.action_launch_in_app))
                            }
                        }
                        OutlinedButton(
                            onClick = { showNewLocalhostDialog = true },
                            modifier = Modifier.testTag("new_localhost_button"),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Workspace")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showAddProfileDialog = true },
                            modifier = Modifier.weight(1f).testTag("add_profile_button"),
                        ) {
                            Icon(Icons.Rounded.Dns, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Remote Server")
                        }
                        OutlinedButton(
                            onClick = { showGitHubDialog = true },
                            modifier = Modifier.weight(1f).testTag("github_connect_button"),
                        ) {
                            Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (gitHubUsername.isBlank()) "GitHub" else "@$gitHubUsername")
                        }
                        OutlinedButton(
                            onClick = {
                                val intent = viewModel.launchTermuxCodeServer()
                                if (intent != null) {
                                    runCatching {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            context.startForegroundService(intent)
                                        } else {
                                            context.startService(intent)
                                        }
                                    }.onFailure {
                                        viewModel.pushNotification(
                                            "warning",
                                            "Termux Intent",
                                            it.message ?: "Enable Termux RUN_COMMAND permission & allow-external-apps=true",
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.testTag("termux_launch_button"),
                        ) {
                            Icon(Icons.Rounded.Terminal, contentDescription = "Launch Termux code-server", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        if (runtimeRegistryEntries.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp).testTag("runtime_registry_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Persisted Runtime & Port Registry (${runtimeRegistryEntries.size})", style = MaterialTheme.typography.titleSmall)
                        runtimeRegistryEntries.take(8).forEach { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${entry.role.label} • :${entry.allocatedPort}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
                                    )
                                    Text(
                                        "${entry.workspaceId} (${entry.environmentScope.name})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = extra.textMuted,
                                    )
                                }
                                Text(
                                    entry.state.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = stateTintColor(entry.state),
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Text(
                "Workbench & Workspace Runtimes (${profiles.size})",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
            )
        }

        items(profiles, key = { it.id }) { profile ->
            val selected = profile.id == activeProfileId
            val devStatus = serverStatuses[profile.localhostPort]
            val stateColor = stateTintColor(profile.runtimeState)

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        shape = MaterialTheme.shapes.medium,
                    )
                    .clickable { viewModel.selectProfile(profile.id) }
                    .testTag("profile_card_${profile.id}"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                profile.url.ifBlank { "Workbench endpoint not configured (requires Remote URL)" },
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Dev Server: ${if (devStatus?.isRunning == true) "RUNNING :${devStatus.port}" else "Stopped"} | API :${profile.apiPort}",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                        }
                        AssistChip(
                            onClick = { viewModel.probeProfile(profile) },
                            label = {
                                Text(
                                    profile.runtimeState.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = stateColor,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            },
                        )
                    }

                    if (profile.workbenchKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE) {
                        when (val st = officialInstallState) {
                            is OfficialRuntimeInstallState.Downloading -> {
                                Text(
                                    "Downloading Official VS Code CLI... ${st.progressPct}% (${st.downloadedBytes / 1024} KB)",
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
                                    "Installed: ${st.binaryKind} (${st.sizeBytes / 1024} KB)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extra.success,
                                )
                            }
                            is OfficialRuntimeInstallState.Failed -> {
                                Text(
                                    "Installer error: ${st.message}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            is OfficialRuntimeInstallState.NotInstalled -> {
                                Text(
                                    st.note,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = extra.textMuted,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (profile.workbenchKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE &&
                            officialInstallState !is OfficialRuntimeInstallState.Installed
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.installOfficialVsCodeCli() },
                                enabled = officialInstallState !is OfficialRuntimeInstallState.Downloading &&
                                    officialInstallState !is OfficialRuntimeInstallState.Extracting,
                                modifier = Modifier.testTag("install_official_vscode_button"),
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = "Install Official VS Code CLI", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Install CLI")
                            }
                        }
                        if (profile.requiresDevServer) {
                            if (devStatus?.isRunning == true) {
                                OutlinedButton(onClick = { viewModel.restartServerForProfile(profile) }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Restart dev server", modifier = Modifier.size(16.dp))
                                }
                                OutlinedButton(onClick = { viewModel.stopServerForProfile(profile) }) {
                                    Icon(Icons.Rounded.Stop, contentDescription = "Stop dev server", modifier = Modifier.size(16.dp))
                                }
                                OutlinedButton(onClick = {
                                    val gwUrl = viewModel.runtime.getGatewayPreviewUrl(profile.workspaceId)
                                        ?: "http://127.0.0.1:${devStatus.port}/index.html"
                                    onLaunchWorkspace(profile, gwUrl)
                                }) {
                                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = "App Preview Only", modifier = Modifier.size(16.dp))
                                }
                            } else {
                                OutlinedButton(onClick = { viewModel.startServerForProfile(profile) }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Start dev server", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Dev")
                                }
                            }
                        }
                        OutlinedButton(onClick = { viewModel.probeProfile(profile) }) {
                            Icon(Icons.Rounded.FavoriteBorder, contentDescription = "Verify endpoint", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Verify")
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            onClick = {
                                viewModel.launchProfileTruthfully(
                                    profile = profile,
                                    onAuthRequired = { showGitHubDialog = true },
                                ) { verification ->
                                    onLaunchWorkspace(verification.profile, verification.targetWorkbenchUrl)
                                }
                            },
                            enabled = !isVerifyingLaunch,
                            modifier = Modifier.testTag("launch_profile_${profile.id}"),
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Launch In App")
                        }
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp).testTag("codespaces_hub_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("GitHub Codespaces Hub", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (gitHubUsername.isBlank()) "PAT / OAuth required" else "@$gitHubUsername",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gitHubUsername.isBlank()) extra.warning else extra.success,
                        )
                    }
                    OutlinedTextField(
                        value = repoOrCodespaceInput,
                        onValueChange = { repoOrCodespaceInput = it },
                        label = { Text(stringResource(R.string.hint_repo_or_codespace_url)) },
                        placeholder = { Text("https://github.com/owner/repo or *.github.dev") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("codespace_repo_input"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                val trimmed = repoOrCodespaceInput.trim()
                                val isDirectGithubDevUrl = trimmed.contains(".github.dev", ignoreCase = true)
                                if (!viewModel.isGitHubAuthenticated() && !isDirectGithubDevUrl) {
                                    pendingRepoInputAfterAuth = trimmed
                                    showGitHubDialog = true
                                } else {
                                    viewModel.fetchCodespacesForRepoOrUrl(repoOrCodespaceInput) { directUrl, title ->
                                        context.startActivity(
                                            VsCodeWorkspaceActivity.createIntent(
                                                context = context,
                                                url = directUrl,
                                                mode = WorkspaceHubMode.GITHUB_CODESPACES,
                                                workspaceSlug = active.workspaceSlug,
                                                title = title,
                                                desktopUserAgent = viewModel.settings.value.desktopUserAgentEnabled,
                                            ),
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("fetch_codespaces_button"),
                        ) {
                            Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (repoOrCodespaceInput.isBlank()) "Fetch My Codespaces" else "Fetch / Open URL")
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.launchLocalCodeServerWorkspace(8080, WorkspaceHubMode.AI_LOCALHOST) { sess ->
                                    context.startActivity(
                                        VsCodeWorkspaceActivity.createIntent(
                                            context = context,
                                            url = sess.workbenchUrl,
                                            mode = WorkspaceHubMode.AI_LOCALHOST,
                                            workspaceSlug = sess.workspaceSlug,
                                            title = "AI Localhost :${sess.port}",
                                            desktopUserAgent = viewModel.settings.value.desktopUserAgentEnabled,
                                            localHttpReady = sess.httpReady,
                                            startupDiagnostics = sess.startupDiagnostics,
                                            launchCommand = sess.launchCommand,
                                            fallbackPreviewUrl = sess.fallbackPreviewUrl,
                                        ),
                                    )
                                }
                            },
                            modifier = Modifier.testTag("launch_chromeless_hub_button"),
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Chromeless IDE")
                        }
                    }
                }
            }
        }

        if (codespaces.isNotEmpty()) {
            item {
                Text(
                    "GitHub Codespaces (${codespaces.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                )
            }
            items(codespaces, key = { it.name }) { cs ->
                Card(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${cs.displayName} (${cs.repositoryFullName})", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "State: ${cs.state} • Branch: ${cs.branch} • ${cs.machineDisplay}" +
                                if (cs.lastUsedAt.isNotBlank()) " • Last used: ${cs.lastUsedAt.take(10)}" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.textMuted,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { viewModel.startOrStopCodespace(cs, start = cs.state != "Available") }) {
                                Text(if (cs.state == "Available") "Stop" else "Start")
                            }
                            Button(onClick = {
                                viewModel.launchCodespaceAndOpen(cs) { webUrl, title ->
                                    context.startActivity(
                                        VsCodeWorkspaceActivity.createIntent(
                                            context = context,
                                            url = webUrl,
                                            mode = WorkspaceHubMode.GITHUB_CODESPACES,
                                            workspaceSlug = cs.repositoryFullName.substringAfterLast('/'),
                                            title = title,
                                            desktopUserAgent = viewModel.settings.value.desktopUserAgentEnabled,
                                        ),
                                    )
                                }
                            }) {
                                Text(if (cs.state == "Available") "Open in VS Code Hub" else "Start & Launch Hub")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewLocalhostDialog) {
        NewLocalhostDialog(
            onDismiss = { showNewLocalhostDialog = false },
            onCreate = { name, port, slug, remoteUrl, remoteFolder, wbKind ->
                viewModel.createLocalhostWorkspace(
                    name = name,
                    preferredDevPort = port,
                    slug = slug,
                    remoteWorkbenchUrl = remoteUrl,
                    remoteFolderPath = remoteFolder,
                    workbenchKind = wbKind,
                    autoStartDevServer = true,
                )
                showNewLocalhostDialog = false
            },
        )
    }

    if (showAddProfileDialog) {
        AddProfileDialog(
            onDismiss = { showAddProfileDialog = false },
            onSave = { name, url, slug, remoteFolder ->
                val isTunnel = url.contains("vscode.dev", ignoreCase = true)
                val p = ServerProfile(
                    id = "custom_${System.currentTimeMillis().toString(36)}",
                    name = name,
                    url = url,
                    mode = if (isTunnel) ConnectionMode.VSCODE_DEV else ConnectionMode.DIRECT_CODE_SERVER,
                    workspaceSlug = slug,
                    projectId = "proj_$slug",
                    workspaceId = "ws_$slug",
                    localhostPort = 0,
                    runtimeKind = LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY,
                    workbenchKind = if (isTunnel) WorkbenchKind.VSCODE_TUNNEL_WEB else WorkbenchKind.REMOTE_CODE_SERVER,
                    remoteFolderPath = remoteFolder,
                    requiresDevServer = false,
                    runtimeState = RuntimeLifecycleState.UNREACHABLE,
                )
                viewModel.addOrUpdateProfile(p)
                showAddProfileDialog = false
            },
        )
    }

    if (showGitHubDialog) {
        GitHubConnectDialog(
            username = gitHubUsername,
            deviceCodePrompt = deviceCodePrompt,
            onDismiss = { showGitHubDialog = false },
            onConnectPat = { token ->
                viewModel.connectGitHubPat(token)
                showGitHubDialog = false
                val pending = pendingRepoInputAfterAuth
                if (!pending.isNullOrBlank()) {
                    pendingRepoInputAfterAuth = null
                    viewModel.fetchCodespacesForRepoOrUrl(pending) { directUrl, title ->
                        context.startActivity(
                            VsCodeWorkspaceActivity.createIntent(
                                context = context,
                                url = directUrl,
                                mode = WorkspaceHubMode.GITHUB_CODESPACES,
                                workspaceSlug = active.workspaceSlug,
                                title = title,
                                desktopUserAgent = viewModel.settings.value.desktopUserAgentEnabled,
                            ),
                        )
                    }
                }
            },
            onRequestDeviceFlow = { clientId -> viewModel.requestGitHubDeviceFlow(clientId) },
            onRefresh = { viewModel.refreshGitHubData(); showGitHubDialog = false },
            onDisconnect = { viewModel.disconnectGitHub(); showGitHubDialog = false },
        )
    }
}

@Composable
private fun stateTintColor(state: RuntimeLifecycleState) = when (state) {
    RuntimeLifecycleState.READY -> LocalVsExtraColors.current.success
    RuntimeLifecycleState.RUNNING, RuntimeLifecycleState.STARTING -> MaterialTheme.colorScheme.primary
    RuntimeLifecycleState.AUTHENTICATION_REQUIRED -> LocalVsExtraColors.current.warning
    RuntimeLifecycleState.RUNTIME_MISSING,
    RuntimeLifecycleState.UNREACHABLE,
    RuntimeLifecycleState.CRASHED -> MaterialTheme.colorScheme.error
}

@Composable
private fun NewLocalhostDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, port: Int, slug: String, remoteUrl: String, remoteFolder: String, wbKind: WorkbenchKind) -> Unit,
) {
    var name by remember { mutableStateOf("Dev Project Workspace") }
    var slug by remember { mutableStateOf("dev-workspace") }
    var port by remember { mutableStateOf("8100") }
    var remoteUrl by remember { mutableStateOf("") }
    var remoteFolder by remember { mutableStateOf("") }
    var wbKind by remember { mutableStateOf(WorkbenchKind.LOCAL_OFFICIAL_VSCODE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Workspace & Runtime") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Workspace Name") }, singleLine = true)
                OutlinedTextField(value = slug, onValueChange = { slug = it }, label = { Text("Workspace Folder Slug") }, singleLine = true)
                OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("Preferred Dev Server Port") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = wbKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE,
                        onClick = { wbKind = WorkbenchKind.LOCAL_OFFICIAL_VSCODE },
                        label = { Text("Official CLI") },
                    )
                    FilterChip(
                        selected = wbKind == WorkbenchKind.REMOTE_CODE_SERVER,
                        onClick = { wbKind = WorkbenchKind.REMOTE_CODE_SERVER },
                        label = { Text("Remote") },
                    )
                    FilterChip(
                        selected = wbKind == WorkbenchKind.TERMUX_CODE_SERVER,
                        onClick = {
                            wbKind = WorkbenchKind.TERMUX_CODE_SERVER
                            if (remoteUrl.isBlank()) remoteUrl = "http://127.0.0.1:8080"
                        },
                        label = { Text("Termux") },
                    )
                }
                if (wbKind == WorkbenchKind.REMOTE_CODE_SERVER || wbKind == WorkbenchKind.TERMUX_CODE_SERVER) {
                    OutlinedTextField(
                        value = remoteUrl,
                        onValueChange = { remoteUrl = it },
                        label = { Text("code-server / OpenVSCode URL") },
                        placeholder = { Text("https://code.example.com or http://127.0.0.1:8080") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = remoteFolder,
                        onValueChange = { remoteFolder = it },
                        label = { Text("Remote Folder Path (optional)") },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onCreate(name, port.toIntOrNull() ?: 8100, slug, remoteUrl, remoteFolder, wbKind)
            }) { Text("Create Workspace") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AddProfileDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, slug: String, remoteFolder: String) -> Unit,
) {
    var name by remember { mutableStateOf("Remote code-server") }
    var url by remember { mutableStateOf("https://vscode.dev") }
    var slug by remember { mutableStateOf("remote-project") }
    var remoteFolder by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Remote VS Code Server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Profile Name") }, singleLine = true)
                OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Workbench URL") }, singleLine = true)
                OutlinedTextField(value = remoteFolder, onValueChange = { remoteFolder = it }, label = { Text("Remote Folder Path (optional)") }, singleLine = true)
                OutlinedTextField(value = slug, onValueChange = { slug = it }, label = { Text("Local Workspace Slug") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    name.trim().ifBlank { "Server" },
                    url.trim(),
                    slug.trim().ifBlank { "workspace" },
                    remoteFolder.trim(),
                )
            }) {
                Text("Save Profile")
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GitHubConnectDialog(
    username: String,
    deviceCodePrompt: DeviceCodePrompt? = null,
    onDismiss: () -> Unit,
    onConnectPat: (String) -> Unit,
    onRequestDeviceFlow: (String) -> Unit = {},
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
) {
    var token by remember { mutableStateOf("") }
    var deviceClientId by remember { mutableStateOf("") }
    var useDeviceFlow by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("github_connect_dialog"),
        title = { Text("GitHub & Codespaces Sign In") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (username.isNotBlank()) {
                    Text("Connected as @$username. Token is stored via Android EncryptedSharedPreferences.")
                } else {
                    Text("Sign in with a GitHub Personal Access Token (`repo`, `codespace`) or OAuth Device Flow to browse and launch Codespaces.")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !useDeviceFlow,
                        onClick = { useDeviceFlow = false },
                        label = { Text("PAT Token") },
                        modifier = Modifier.testTag("github_tab_pat"),
                    )
                    FilterChip(
                        selected = useDeviceFlow,
                        onClick = { useDeviceFlow = true },
                        label = { Text("OAuth Device Flow") },
                        modifier = Modifier.testTag("github_tab_device_flow"),
                    )
                }
                if (!useDeviceFlow) {
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("GitHub PAT (ghp_... / github_pat_...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("github_pat_input"),
                    )
                } else {
                    OutlinedTextField(
                        value = deviceClientId,
                        onValueChange = { deviceClientId = it },
                        label = { Text("GitHub OAuth App Client ID") },
                        placeholder = { Text("Ov23li...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("github_device_client_id_input"),
                    )
                    deviceCodePrompt?.let { dc ->
                        Text(
                            "Enter code ${dc.userCode} at ${dc.verificationUri}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("github_device_code_banner"),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (username.isNotBlank()) {
                    OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                    OutlinedButton(onClick = onRefresh) { Text("Sync") }
                }
                Button(
                    onClick = {
                        if (useDeviceFlow) {
                            if (deviceClientId.isNotBlank()) onRequestDeviceFlow(deviceClientId.trim())
                        } else {
                            if (token.isNotBlank()) onConnectPat(token.trim()) else onDismiss()
                        }
                    },
                    modifier = Modifier.testTag("github_connect_confirm_button"),
                ) {
                    Text(
                        when {
                            useDeviceFlow -> "Start Device Flow"
                            token.isNotBlank() -> "Connect"
                            else -> "Done"
                        },
                    )
                }
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Close") } },
    )
}
