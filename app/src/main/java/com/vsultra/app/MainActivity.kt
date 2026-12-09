package com.vsultra.app

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.flowOf
import com.vsultra.app.core.firebase.FirestoreSyncRepository
import com.vsultra.app.core.firebase.authStateFlow
import com.vsultra.app.core.firebase.configureAppCheck
import com.vsultra.app.domain.AppRoute
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.components.AccountLoginHubDialog
import com.vsultra.app.ui.components.RuntimeDiagnosticsDialog
import com.vsultra.app.ui.components.TopRightAccountCornerActions
import com.vsultra.app.ui.screens.AiChatScreen
import com.vsultra.app.ui.screens.KnowledgeHubScreen
import com.vsultra.app.ui.screens.PhoneFilesScreen
import com.vsultra.app.ui.screens.ProfilesScreen
import com.vsultra.app.ui.screens.SettingsScreen
import com.vsultra.app.ui.screens.UserTerminalScreen
import com.vsultra.app.ui.screens.WorkspaceWebViewScreen
import com.vsultra.app.ui.theme.VsUltraTheme
import com.vsultra.app.ui.workspace.VsCodeWorkspaceActivity
import com.vsultra.app.viewmodel.VsUltraViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        setContent {
            VsUltraRootApp(activity = this)
        }
    }
}

@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun VsUltraRootApp(activity: Activity) {
    val auth = remember { runCatching { Firebase.auth }.getOrNull() }
    val authFlow = remember(auth) { auth?.authStateFlow() ?: flowOf<FirebaseUser?>(null) }
    val currentUser by authFlow.collectAsStateWithLifecycle(initialValue = auth?.currentUser)
    val widthSizeClass = calculateWindowSizeClass(activity).widthSizeClass

    val viewModel: VsUltraViewModel = viewModel(
        key = "vsultra_root",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                VsUltraViewModel(
                    appContext = app,
                    firestoreRepo = FirestoreSyncRepository.safeCreate(app),
                )
            }
        },
    )

    LaunchedEffect(currentUser?.uid) {
        viewModel.onAuthUserChanged()
    }

    VsUltraAppShell(viewModel = viewModel, widthSizeClass = widthSizeClass)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VsUltraAppShell(
    viewModel: VsUltraViewModel,
    widthSizeClass: WindowWidthSizeClass,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
    val serverStatuses by viewModel.serverStatuses.collectAsStateWithLifecycle()
    val runtimeRegistryEntries by viewModel.runtimeRegistryEntries.collectAsStateWithLifecycle()
    val isVerifyingLaunch by viewModel.isVerifyingLaunch.collectAsStateWithLifecycle()
    val pendingLaunchVerification by viewModel.pendingLaunchVerification.collectAsStateWithLifecycle()
    val workspaceFiles by viewModel.workspaceFiles.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val terminals by viewModel.terminals.collectAsStateWithLifecycle()
    val activeTerminalId by viewModel.activeTerminalId.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val activeRole by viewModel.activeChatRole.collectAsStateWithLifecycle()
    val aiMode by viewModel.aiExecutionMode.collectAsStateWithLifecycle()
    val agentSteps by viewModel.agentSteps.collectAsStateWithLifecycle()
    val pendingConf by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val isStreaming by viewModel.isChatStreaming.collectAsStateWithLifecycle()
    val codespaces by viewModel.codespaces.collectAsStateWithLifecycle()
    val gitHubUser by viewModel.gitHubUsername.collectAsStateWithLifecycle()
    val ownerState by viewModel.ownerState.collectAsStateWithLifecycle()
    val backups by viewModel.backups.collectAsStateWithLifecycle()
    val cloudBackupManifests by viewModel.cloudBackupManifests.collectAsStateWithLifecycle()
    val interruptedSpring by viewModel.interruptedSpring.collectAsStateWithLifecycle()
    val activeSpring by viewModel.activeSpring.collectAsStateWithLifecycle()
    val notifications by viewModel.notifications.collectAsStateWithLifecycle()
    val isPinLocked by viewModel.isPinLocked.collectAsStateWithLifecycle()
    val deviceCodePrompt by viewModel.deviceCodePrompt.collectAsStateWithLifecycle()
    val firebaseAvailability by viewModel.firebaseAvailability.collectAsStateWithLifecycle()
    val seedRepos by viewModel.seedRepos.collectAsStateWithLifecycle()
    val languageProfiles by viewModel.languageProfiles.collectAsStateWithLifecycle()
    val repoPatterns by viewModel.repoPatterns.collectAsStateWithLifecycle()
    val availableSkills by viewModel.availableSkills.collectAsStateWithLifecycle()
    val brainSyncStatus by viewModel.brainSyncStatus.collectAsStateWithLifecycle()
    val latestAuditReport by viewModel.latestAuditReport.collectAsStateWithLifecycle()
    val officialInstallState by viewModel.officialInstallState.collectAsStateWithLifecycle()
    var showAccountHubDialog by remember { mutableStateOf(false) }

    val context = LocalContext.current
    LaunchedEffect(settings.privacyShieldEnabled) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        if (settings.privacyShieldEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val latestNote = notifications.firstOrNull()
    LaunchedEffect(latestNote?.id) {
        if (latestNote != null) {
            snackbarHostState.showSnackbar("${latestNote.title}: ${latestNote.detail}")
        }
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val isInWebView = destination?.hasRoute<AppRoute.WorkspaceWebView>() == true

    val navItems = listOf(
        Triple(AppRoute.Servers, stringResource(R.string.nav_servers), Icons.Rounded.Dns),
        Triple(AppRoute.Terminal, stringResource(R.string.nav_terminal), Icons.Rounded.Terminal),
        Triple(AppRoute.Files, stringResource(R.string.nav_files), Icons.Rounded.Folder),
        Triple(AppRoute.AiChat, stringResource(R.string.nav_ai_chat), Icons.Rounded.AutoAwesome),
        Triple(AppRoute.Settings, stringResource(R.string.nav_settings), Icons.Rounded.Settings),
    )

    VsUltraTheme(preset = settings.themePreset) {
        if (isPinLocked) {
            var pinAttempt by remember { mutableStateOf("") }
            var pinError by remember { mutableStateOf<String?>(null) }
            Surface(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("VS Ultra Workspace Locked", style = MaterialTheme.typography.headlineMedium)
                        OutlinedTextField(
                            value = pinAttempt,
                            onValueChange = { pinAttempt = it; pinError = null },
                            label = { Text("Enter App Lock PIN") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                        )
                        pinError?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Button(
                            onClick = {
                                if (!viewModel.unlockPin(pinAttempt)) {
                                    pinError = "Incorrect PIN. Please try again."
                                } else {
                                    pinAttempt = ""
                                }
                            },
                            modifier = Modifier.testTag("unlock_pin_button"),
                        ) {
                            Icon(Icons.Rounded.LockOpen, contentDescription = null)
                            Text("  Unlock Session")
                        }
                    }
                }
            }
            return@VsUltraTheme
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                if (!isInWebView) {
                    TopAppBar(
                        title = {
                            val active = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()
                            Column {
                                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "${active.name} (${active.workspaceSlug})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        actions = {
                            TopRightAccountCornerActions(
                                ownerState = ownerState,
                                gitHubUsername = gitHubUser,
                                onOpenAccountHub = { showAccountHubDialog = true },
                            )
                        },
                    )
                }
            },
            bottomBar = {
                if (!isInWebView && widthSizeClass == WindowWidthSizeClass.Compact) {
                    NavigationBar {
                        navItems.forEach { (route, label, icon) ->
                            val selected = destination?.hasRoute(route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    if (!selected) {
                                        navController.navigate(route) {
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_${label.lowercase().replace(' ', '_')}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(if (isInWebView) androidx.compose.foundation.layout.PaddingValues(0.dp) else innerPadding)) {
                if (!isInWebView && widthSizeClass != WindowWidthSizeClass.Compact) {
                    NavigationRail {
                        navItems.forEach { (route, label, icon) ->
                            val selected = destination?.hasRoute(route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    if (!selected) {
                                        navController.navigate(route) {
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    NavHost(navController = navController, startDestination = AppRoute.Servers) {
                        composable<AppRoute.Servers> {
                            ProfilesScreen(
                                viewModel = viewModel,
                                profiles = profiles,
                                activeProfileId = activeProfileId,
                                serverStatuses = serverStatuses,
                                runtimeRegistryEntries = runtimeRegistryEntries,
                                isVerifyingLaunch = isVerifyingLaunch,
                                codespaces = codespaces,
                                gitHubUsername = gitHubUser,
                                onLaunchWorkspace = { profile, overrideUrl ->
                                    val target = overrideUrl?.takeIf { it.isNotBlank() } ?: profile.url
                                    val isDevPreviewOverride = !overrideUrl.isNullOrBlank() && overrideUrl.contains("/preview/")
                                    val mode = when {
                                        isDevPreviewOverride -> WorkspaceHubMode.PORT_PREVIEW
                                        profile.workbenchKind == WorkbenchKind.GITHUB_CODESPACES -> WorkspaceHubMode.GITHUB_CODESPACES
                                        profile.workbenchKind == WorkbenchKind.TERMUX_CODE_SERVER -> WorkspaceHubMode.BUILTIN_TERMINAL
                                        else -> WorkspaceHubMode.AI_LOCALHOST
                                    }
                                    context.startActivity(
                                        VsCodeWorkspaceActivity.createIntent(
                                            context = context,
                                            url = target,
                                            mode = mode,
                                            workspaceSlug = profile.workspaceSlug,
                                            title = profile.name,
                                            desktopUserAgent = settings.desktopUserAgentEnabled,
                                            localHttpReady = (profile.workbenchKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE && profile.isHealthy) || isDevPreviewOverride,
                                        ),
                                    )
                                },
                            )
                        }
                        composable<AppRoute.Terminal> {
                            UserTerminalScreen(
                                viewModel = viewModel,
                                sessions = terminals,
                                activeSessionId = activeTerminalId,
                                serverStatuses = serverStatuses,
                                onFixWithAi = {
                                    navController.navigate(AppRoute.AiChat) {
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                            )
                        }
                        composable<AppRoute.Files> {
                            val active = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()
                            PhoneFilesScreen(
                                viewModel = viewModel,
                                workspaceSlug = active.workspaceSlug,
                                files = workspaceFiles,
                                searchResults = searchResults,
                            )
                        }
                        composable<AppRoute.AiChat> {
                            AiChatScreen(
                                viewModel = viewModel,
                                messages = chatMessages,
                                activeRole = activeRole,
                                executionMode = aiMode,
                                selectedModelId = settings.selectedModelId,
                                isStreaming = isStreaming,
                                agentSteps = agentSteps,
                                pendingConfirmation = pendingConf,
                                interruptedSpring = interruptedSpring,
                                onOpenKnowledgeHub = {
                                    navController.navigate(AppRoute.Knowledge) { launchSingleTop = true }
                                },
                            )
                        }
                        composable<AppRoute.Settings> {
                            SettingsScreen(
                                viewModel = viewModel,
                                settings = settings,
                                ownerState = ownerState,
                                backups = backups,
                                cloudManifests = cloudBackupManifests,
                                firebaseAvailability = firebaseAvailability,
                                onOpenKnowledgeHub = {
                                    navController.navigate(AppRoute.Knowledge) { launchSingleTop = true }
                                },
                            )
                        }
                        composable<AppRoute.Knowledge> {
                            KnowledgeHubScreen(
                                viewModel = viewModel,
                                repos = seedRepos,
                                languages = languageProfiles,
                                patterns = repoPatterns,
                                skills = availableSkills,
                                syncStatus = brainSyncStatus,
                                latestAudit = latestAuditReport,
                                onBack = { navController.popBackStack() },
                                onAskAiPrompt = { prompt ->
                                    navController.navigate(AppRoute.AiChat) { launchSingleTop = true }
                                    viewModel.sendChatPrompt(prompt)
                                },
                            )
                        }
                        composable<AppRoute.WorkspaceWebView> { entry ->
                            val route = entry.toRoute<AppRoute.WorkspaceWebView>()
                            val profile = profiles.firstOrNull { it.id == route.profileId } ?: profiles.first()
                            val srvStatus = serverStatuses[profile.localhostPort]
                            WorkspaceWebViewScreen(
                                viewModel = viewModel,
                                profile = profile,
                                overrideUrl = route.overrideUrl,
                                serverStatus = srvStatus,
                                springCheckpoint = activeSpring,
                                fabXFraction = settings.fabXFraction,
                                fabYFraction = settings.fabYFraction,
                                onExitWorkspace = { navController.popBackStack() },
                                onJumpToTerminal = { navController.navigate(AppRoute.Terminal) },
                                onJumpToAiChat = { navController.navigate(AppRoute.AiChat) },
                                onJumpToServers = { navController.navigate(AppRoute.Servers) },
                            )
                        }
                    }
                }
            }
        }

        pendingLaunchVerification?.let { verification ->
            val previewUrl = if (verification.devServerHealthy && verification.devServerPort > 0) {
                viewModel.runtime.getGatewayPreviewUrl(verification.workspaceId)
                    ?: "http://127.0.0.1:${verification.devServerPort}/index.html"
            } else {
                null
            }
            RuntimeDiagnosticsDialog(
                verification = verification,
                devPreviewUrl = previewUrl,
                officialInstallState = officialInstallState,
                onInstallOfficialVsCode = { url -> viewModel.installOfficialVsCodeCli(url) },
                onDismiss = { viewModel.clearLaunchVerification() },
                onRetry = { updatedProfile ->
                    viewModel.clearLaunchVerification()
                    viewModel.launchProfileTruthfully(updatedProfile) { verified ->
                        val mode = if (verified.profile.workbenchKind == WorkbenchKind.GITHUB_CODESPACES) {
                            WorkspaceHubMode.GITHUB_CODESPACES
                        } else {
                            WorkspaceHubMode.AI_LOCALHOST
                        }
                        context.startActivity(
                            VsCodeWorkspaceActivity.createIntent(
                                context = context,
                                url = verified.targetWorkbenchUrl,
                                mode = mode,
                                workspaceSlug = verified.profile.workspaceSlug,
                                title = verified.profile.name,
                                desktopUserAgent = settings.desktopUserAgentEnabled,
                                localHttpReady = verified.workbenchVerified,
                            ),
                        )
                    }
                },
                onSaveRemoteEndpoint = { profileId, url, remoteFolder ->
                    viewModel.updateProfileWorkbenchEndpoint(profileId, url, remoteFolder)
                },
                onOpenAccountHub = {
                    viewModel.clearLaunchVerification()
                    showAccountHubDialog = true
                },
                onLaunchTermux = {
                    val intent = viewModel.launchTermuxCodeServer(verification.workspaceDirPath)
                    if (intent != null) {
                        runCatching { context.startService(intent) }
                            .onFailure { viewModel.pushNotification("warning", "Termux Intent", it.message ?: "Enable Termux RUN_COMMAND permission") }
                    }
                },
                onOpenDevPreview = { url ->
                    viewModel.clearLaunchVerification()
                    context.startActivity(
                        VsCodeWorkspaceActivity.createIntent(
                            context = context,
                            url = url,
                            mode = WorkspaceHubMode.PORT_PREVIEW,
                            workspaceSlug = verification.profile.workspaceSlug,
                            title = "Port Preview",
                            desktopUserAgent = settings.desktopUserAgentEnabled,
                        ),
                    )
                },
            )
        }

        if (showAccountHubDialog) {
            AccountLoginHubDialog(
                ownerState = ownerState,
                gitHubUsername = gitHubUser,
                deviceCodePrompt = deviceCodePrompt,
                firebaseAvailability = firebaseAvailability,
                onDismiss = { showAccountHubDialog = false },
                onGoogleAuthChanged = { viewModel.onAuthUserChanged() },
                onConnectGitHubPat = { token -> viewModel.connectGitHubPat(token) },
                onDisconnectGitHub = { viewModel.disconnectGitHub() },
                onRequestGitHubDeviceFlow = { clientId -> viewModel.requestGitHubDeviceFlow(clientId) },
                onAuthNotification = { sev, title, detail ->
                    viewModel.pushNotification(sev, title, detail)
                },
            )
        }
    }
}
