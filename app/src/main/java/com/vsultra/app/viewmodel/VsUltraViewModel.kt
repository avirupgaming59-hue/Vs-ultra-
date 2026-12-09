package com.vsultra.app.viewmodel

import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.vsultra.app.core.agent.AgentBrowserSubsystem
import com.vsultra.app.core.agent.AgentPerformanceTracker
import com.vsultra.app.core.agent.AndroidBuildDoctor
import com.vsultra.app.core.agent.AutonomousCodingAgent
import com.vsultra.app.core.agent.BackgroundProcessManager
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SelfEvolutionEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.agent.TaskPlanManager
import com.vsultra.app.core.ai.AiAgentEngine
import com.vsultra.app.core.ai.AiOrchestratorRouter
import com.vsultra.app.core.ai.ByokProviderConfig
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.CodingPlaybookProvider
import com.vsultra.app.core.ai.KnowledgeDocs
import com.vsultra.app.core.ai.ModelCapabilityAnalyzer
import com.vsultra.app.core.ai.ModelDiscoveryManager
import com.vsultra.app.core.ai.ProviderConfigStore
import com.vsultra.app.core.ai.RoutingDecision
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.backup.SeparatedBackupManager
import com.vsultra.app.core.firebase.FirestoreSyncRepository
import com.vsultra.app.core.github.DeviceCodePrompt
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.core.knowledge.GitHubRepoCrawler
import com.vsultra.app.core.knowledge.KnowledgeRefreshScheduler
import com.vsultra.app.core.knowledge.LanguageAndSecurityAuditor
import com.vsultra.app.core.knowledge.RepoKnowledgeDistiller
import com.vsultra.app.core.knowledge.UnifiedBrainStore
import com.vsultra.app.core.runtime.LocalWorkspaceService
import com.vsultra.app.core.runtime.LocalWorkspaceServiceState
import com.vsultra.app.core.runtime.OfficialRuntimeInstallState
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.security.OwnerSecurityManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.AiDiscoveryStatus
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.AppSettingsState
import com.vsultra.app.domain.BackupPackageSummary
import com.vsultra.app.domain.BrainSyncStatus
import com.vsultra.app.domain.ChatMessage
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.CloudBackupManifestDoc
import com.vsultra.app.domain.CloudWorkspaceDoc
import com.vsultra.app.domain.CodeAuditReport
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.core.firebase.checkFirebaseAvailability
import com.vsultra.app.domain.DiscoveredAiModel
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.FirebaseAvailabilityState
import com.vsultra.app.domain.GitHubRepoRecord
import com.vsultra.app.domain.LanguageProfile
import com.vsultra.app.domain.LocalCodeServerSession
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.LocalhostRuntimeKind
import com.vsultra.app.domain.NotificationItem
import com.vsultra.app.domain.OwnerRoleState
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.RepoPatternCard
import com.vsultra.app.domain.RestoreConflictPolicy
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.RuntimePortRole
import com.vsultra.app.domain.RuntimeRegistryEntry
import com.vsultra.app.domain.SeedRepoEntry
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.SkillMetadata
import com.vsultra.app.domain.SpringCheckpoint
import com.vsultra.app.domain.SpringPhase
import com.vsultra.app.domain.TerminalEnvironment
import com.vsultra.app.domain.TerminalOutputLine
import com.vsultra.app.domain.TerminalSessionState
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkbenchLaunchVerification
import com.vsultra.app.domain.WorkspaceFile
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.domain.WorkspaceSearchMatch
import com.vsultra.app.ui.theme.ThemePreset
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Context.vsUltraDataStore by preferencesDataStore(name = "vsultra_prefs")

class VsUltraViewModel(
    private val appContext: Context,
    private val firestoreRepo: FirestoreSyncRepository,
) : ViewModel() {

    val storage = InternalStorageManager(appContext)
    val runtime = RuntimeManager(appContext, storage)
    val spring = SpringRecoveryEngine(storage)
    val ownerSecurity = OwnerSecurityManager(appContext, storage)
    val backupManager = SeparatedBackupManager(storage, ownerSecurity)
    val gitHubService = GitHubService(appContext)
    val persistentMemory = PersistentMemoryEngine(appContext, storage)
    val skillRegistry = SkillRegistryManager(storage, appContext)
    val browserSubsystem = AgentBrowserSubsystem()
    val buildDoctor = AndroidBuildDoctor(storage, runtime, browserSubsystem)
    val taskPlanManager = TaskPlanManager()
    val backgroundProcessManager = BackgroundProcessManager(storage)
    val unifiedBrainStore = UnifiedBrainStore(appContext, storage, skillRegistry, persistentMemory)
    val gitHubRepoCrawler = GitHubRepoCrawler(gitHubService)
    val repoKnowledgeDistiller = RepoKnowledgeDistiller(unifiedBrainStore)
    val languageAndSecurityAuditor = LanguageAndSecurityAuditor(unifiedBrainStore, storage)
    val githubKnowledgeEngine = GitHubKnowledgeEngine(
        brainStore = unifiedBrainStore,
        crawler = gitHubRepoCrawler,
        distiller = repoKnowledgeDistiller,
        auditor = languageAndSecurityAuditor,
        storage = storage,
    )
    val agentPerformanceTracker = AgentPerformanceTracker(storage)
    val selfEvolutionEngine = SelfEvolutionEngine(
        storage = storage,
        skillRegistry = skillRegistry,
        memoryEngine = persistentMemory,
        performanceTracker = agentPerformanceTracker,
        brainStore = unifiedBrainStore,
    )
    val aiTools = AiWorkspaceTools(
        storage = storage,
        runtime = runtime,
        spring = spring,
        memoryEngine = persistentMemory,
        skillRegistry = skillRegistry,
        browserSubsystem = browserSubsystem,
        buildDoctor = buildDoctor,
        taskPlanManager = taskPlanManager,
        backgroundProcessManager = backgroundProcessManager,
        knowledgeEngine = githubKnowledgeEngine,
        performanceTracker = agentPerformanceTracker,
        selfEvolutionEngine = selfEvolutionEngine,
    )
    val autonomousAgent = AutonomousCodingAgent(
        storage = storage,
        runtime = runtime,
        spring = spring,
        memoryEngine = persistentMemory,
        skillRegistry = skillRegistry,
        browserSubsystem = browserSubsystem,
        buildDoctor = buildDoctor,
        taskPlanManager = taskPlanManager,
        backgroundProcessManager = backgroundProcessManager,
        knowledgeEngine = githubKnowledgeEngine,
        performanceTracker = agentPerformanceTracker,
        selfEvolutionEngine = selfEvolutionEngine,
    )
    val knowledgeRefreshScheduler = KnowledgeRefreshScheduler(
        context = appContext,
        knowledgeEngine = githubKnowledgeEngine,
        autonomousAgent = autonomousAgent,
        selfEvolutionEngine = selfEvolutionEngine,
    )
    val providerConfigStore = ProviderConfigStore(appContext)
    val modelDiscoveryManager = ModelDiscoveryManager(storage)
    val modelCapabilityAnalyzer = ModelCapabilityAnalyzer(storage)
    val codingPlaybookProvider = CodingPlaybookProvider(appContext)
    val aiOrchestratorRouter = AiOrchestratorRouter(
        providerStore = providerConfigStore,
        discoveryManager = modelDiscoveryManager,
        analyzer = modelCapabilityAnalyzer,
        playbookProvider = codingPlaybookProvider,
    )
    val aiAgent = AiAgentEngine(
        tools = aiTools,
        orchestratorRouter = aiOrchestratorRouter,
        autonomousAgent = autonomousAgent,
        knowledgeEngine = githubKnowledgeEngine,
        performanceTracker = agentPerformanceTracker,
        selfEvolutionEngine = selfEvolutionEngine,
    )

    private val _settings = MutableStateFlow(AppSettingsState())
    val settings: StateFlow<AppSettingsState> = _settings.asStateFlow()

    private val _profiles = MutableStateFlow(defaultUserProfiles())
    val profiles: StateFlow<List<ServerProfile>> = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow("srv_vscode_dev")
    val activeProfileId: StateFlow<String> = _activeProfileId.asStateFlow()

    private val _workspaceFiles = MutableStateFlow<List<WorkspaceFile>>(emptyList())
    val workspaceFiles: StateFlow<List<WorkspaceFile>> = _workspaceFiles.asStateFlow()

    private val _searchResults = MutableStateFlow<List<WorkspaceSearchMatch>>(emptyList())
    val searchResults: StateFlow<List<WorkspaceSearchMatch>> = _searchResults.asStateFlow()

    private val _pendingLaunchVerification = MutableStateFlow<WorkbenchLaunchVerification?>(null)
    val pendingLaunchVerification: StateFlow<WorkbenchLaunchVerification?> = _pendingLaunchVerification.asStateFlow()

    private val _isVerifyingLaunch = MutableStateFlow(false)
    val isVerifyingLaunch: StateFlow<Boolean> = _isVerifyingLaunch.asStateFlow()

    private val _notifications = MutableStateFlow<List<NotificationItem>>(emptyList())
    val notifications: StateFlow<List<NotificationItem>> = _notifications.asStateFlow()

    private val _terminals = MutableStateFlow<List<TerminalSessionState>>(emptyList())
    val terminals: StateFlow<List<TerminalSessionState>> = _terminals.asStateFlow()

    private val _activeTerminalId = MutableStateFlow("term_user_1")
    val activeTerminalId: StateFlow<String> = _activeTerminalId.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()

    private val _activeChatRole = MutableStateFlow(ChatRole.ARCHITECT)
    val activeChatRole: StateFlow<ChatRole> = _activeChatRole.asStateFlow()

    private val _aiExecutionMode = MutableStateFlow(AiExecutionMode.STANDARD)
    val aiExecutionMode: StateFlow<AiExecutionMode> = _aiExecutionMode.asStateFlow()

    private val _agentSteps = MutableStateFlow<List<AgentExecutionStep>>(emptyList())
    val agentSteps: StateFlow<List<AgentExecutionStep>> = _agentSteps.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingToolConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingToolConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _isChatStreaming = MutableStateFlow(false)
    val isChatStreaming: StateFlow<Boolean> = _isChatStreaming.asStateFlow()

    private val _gitHubUsername = MutableStateFlow(gitHubService.getStoredUsername())
    val gitHubUsername: StateFlow<String> = _gitHubUsername.asStateFlow()

    private val _gitHubRepos = MutableStateFlow<List<GitHubRepoRecord>>(emptyList())
    val gitHubRepos: StateFlow<List<GitHubRepoRecord>> = _gitHubRepos.asStateFlow()

    private val _codespaces = MutableStateFlow<List<CodespaceRecord>>(emptyList())
    val codespaces: StateFlow<List<CodespaceRecord>> = _codespaces.asStateFlow()

    private val _isCodespacesLoading = MutableStateFlow(false)
    val isCodespacesLoading: StateFlow<Boolean> = _isCodespacesLoading.asStateFlow()

    private val _codespacesStatusNote = MutableStateFlow<String?>(null)
    val codespacesStatusNote: StateFlow<String?> = _codespacesStatusNote.asStateFlow()

    private val _localCodeServerSession = MutableStateFlow<LocalCodeServerSession?>(null)
    val localCodeServerSession: StateFlow<LocalCodeServerSession?> = _localCodeServerSession.asStateFlow()

    private val _deviceCodePrompt = MutableStateFlow<DeviceCodePrompt?>(null)
    val deviceCodePrompt: StateFlow<DeviceCodePrompt?> = _deviceCodePrompt.asStateFlow()

    private val _backups = MutableStateFlow<List<BackupPackageSummary>>(emptyList())
    val cloudBackupManifests: StateFlow<List<CloudBackupManifestDoc>> get() = _cloudBackupManifests
    private val _cloudBackupManifests = MutableStateFlow<List<CloudBackupManifestDoc>>(emptyList())
    val backups: StateFlow<List<BackupPackageSummary>> = _backups.asStateFlow()

    private val _interruptedSpring = MutableStateFlow<SpringCheckpoint?>(null)
    val interruptedSpring: StateFlow<SpringCheckpoint?> = _interruptedSpring.asStateFlow()

    private val _byokConfig = MutableStateFlow(ByokProviderConfig())
    val byokConfig: StateFlow<ByokProviderConfig> = _byokConfig.asStateFlow()

    private val _firebaseAvailability = MutableStateFlow(checkFirebaseAvailability(appContext))
    val firebaseAvailability: StateFlow<FirebaseAvailabilityState> = _firebaseAvailability.asStateFlow()

    private val _isPinLocked = MutableStateFlow(false)
    val isPinLocked: StateFlow<Boolean> = _isPinLocked.asStateFlow()

    val serverStatuses: StateFlow<Map<Int, LocalServerStatus>> = runtime.serverStatuses
    val runtimeRegistryEntries: StateFlow<List<RuntimeRegistryEntry>> = runtime.registry.records
    val officialInstallState: StateFlow<OfficialRuntimeInstallState> = runtime.officialInstaller.installState
    val localWorkspaceServiceState: StateFlow<LocalWorkspaceServiceState> = LocalWorkspaceService.serviceState
    val ownerState: StateFlow<OwnerRoleState> = ownerSecurity.state
    val activeSpring: StateFlow<SpringCheckpoint?> = spring.activeCheckpoint
    val providerConfigs: StateFlow<List<ProviderConfig>> = providerConfigStore.providers
    val discoveredModels: StateFlow<List<DiscoveredAiModel>> = modelDiscoveryManager.catalog
    val analyzedModels: StateFlow<List<AnalyzedModelProfile>> = modelCapabilityAnalyzer.profiles
    val aiDiscoveryStatus: StateFlow<AiDiscoveryStatus> = aiOrchestratorRouter.discoveryStatus
    val lastRoutingDecision: StateFlow<RoutingDecision?> = aiOrchestratorRouter.lastRoutingDecision
    val inspectorState: StateFlow<AgentInspectorState> = autonomousAgent.inspectorState
    val availableSkills: StateFlow<List<SkillMetadata>> = skillRegistry.catalog
    val seedRepos: StateFlow<List<SeedRepoEntry>> = unifiedBrainStore.repos
    val languageProfiles: StateFlow<List<LanguageProfile>> = unifiedBrainStore.languages
    val repoPatterns: StateFlow<List<RepoPatternCard>> = unifiedBrainStore.patterns
    val brainSyncStatus: StateFlow<BrainSyncStatus> = unifiedBrainStore.syncStatus

    private val _latestAuditReport = MutableStateFlow<CodeAuditReport?>(null)
    val latestAuditReport: StateFlow<CodeAuditReport?> = _latestAuditReport.asStateFlow()

    private var chatJob: Job? = null
    private var deviceFlowJob: Job? = null
    private val securePinPrefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            "vsultra_app_pin",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    init {
        loadPreferences()
        storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug)
        refreshFiles()
        loadByokConfig()
        viewModelScope.launch(Dispatchers.IO) {
            refreshBackups()
            githubKnowledgeEngine.initialize()
            agentPerformanceTracker.initialize()
            selfEvolutionEngine.initialize()
            autonomousAgent.publishInspectorSnapshot()
            knowledgeRefreshScheduler.schedulePeriodicWifiIdleSync()
        }
        initDefaultTerminals()
        _interruptedSpring.value = spring.loadLatestInterruptedCheckpoint()
        syncFirebaseAccountAndWorkspaces()
    }

    fun activeProfile(): ServerProfile =
        _profiles.value.firstOrNull { it.id == _activeProfileId.value } ?: _profiles.value.first()

    private fun defaultUserProfiles(): List<ServerProfile> = listOf(
        ServerProfile(
            id = "srv_vscode_dev",
            name = "Official VS Code Web (vscode.dev)",
            url = "https://vscode.dev",
            mode = ConnectionMode.VSCODE_DEV,
            workspaceSlug = "remote-web",
            projectId = "proj_vscode_dev",
            workspaceId = "ws_remote-web",
            localhostPort = 0,
            runtimeKind = LocalhostRuntimeKind.REMOTE_CLOUD_IDE,
            workbenchKind = WorkbenchKind.VSCODE_TUNNEL_WEB,
            requiresDevServer = false,
            autoStartLocalhost = false,
            isDefault = true,
            environmentScope = EnvironmentScope.USER_FACING,
            runtimeState = RuntimeLifecycleState.READY,
        ),
        ServerProfile(
            id = "srv_local_official_vscode",
            name = "Local Official VS Code (code serve-web)",
            url = "http://127.0.0.1:8080",
            mode = ConnectionMode.LOCAL_OFFICIAL_VSCODE,
            workspaceSlug = "ai-workspace",
            projectId = "proj_user_default",
            workspaceId = "ws_ai-workspace",
            localhostPort = 0, // Dynamically allocated when Project Dev Server starts
            runtimeKind = LocalhostRuntimeKind.LOCAL_OFFICIAL_VSCODE_CLI,
            workbenchKind = WorkbenchKind.LOCAL_OFFICIAL_VSCODE,
            requiresDevServer = true,
            autoStartLocalhost = true,
            isDefault = false,
            environmentScope = EnvironmentScope.USER_FACING,
            runtimeState = if (runtime.officialInstaller.findInstalledBinary() != null) {
                RuntimeLifecycleState.STARTING
            } else {
                RuntimeLifecycleState.RUNTIME_MISSING
            },
        ),
        ServerProfile(
            id = "srv_codespaces",
            name = "GitHub Codespaces",
            url = "https://github.com/codespaces",
            mode = ConnectionMode.GITHUB_CODESPACES,
            workspaceSlug = "codespaces",
            projectId = "proj_codespaces",
            workspaceId = "ws_codespaces",
            localhostPort = 0,
            runtimeKind = LocalhostRuntimeKind.REMOTE_CLOUD_IDE,
            workbenchKind = WorkbenchKind.GITHUB_CODESPACES,
            requiresDevServer = false,
            autoStartLocalhost = false,
            environmentScope = EnvironmentScope.USER_FACING,
            runtimeState = if (gitHubService.getStoredToken().isBlank()) RuntimeLifecycleState.AUTHENTICATION_REQUIRED else RuntimeLifecycleState.UNREACHABLE,
        ),
        ServerProfile(
            id = "srv_termux_fallback",
            name = "Termux code-server (Local Binary)",
            url = "http://127.0.0.1:8080",
            mode = ConnectionMode.DIRECT_CODE_SERVER,
            workspaceSlug = "ai-workspace",
            projectId = "proj_termux_ide",
            workspaceId = "ws_ai-workspace",
            localhostPort = 0, // Dev server dynamically allocated separately from Workbench :8080
            runtimeKind = LocalhostRuntimeKind.EXTERNAL_TERMUX_CODE_SERVER,
            workbenchKind = WorkbenchKind.TERMUX_CODE_SERVER,
            requiresDevServer = true,
            autoStartLocalhost = false,
            environmentScope = EnvironmentScope.USER_FACING,
            runtimeState = RuntimeLifecycleState.UNREACHABLE,
        ),
        ServerProfile(
            id = "srv_remote_primary",
            name = "Remote VS Code / code-server (Custom)",
            url = "",
            mode = ConnectionMode.DIRECT_CODE_SERVER,
            workspaceSlug = "ai-workspace",
            projectId = "proj_remote_default",
            workspaceId = "ws_ai-workspace",
            localhostPort = 0,
            runtimeKind = LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY,
            workbenchKind = WorkbenchKind.REMOTE_CODE_SERVER,
            requiresDevServer = false,
            autoStartLocalhost = false,
            environmentScope = EnvironmentScope.USER_FACING,
            runtimeState = RuntimeLifecycleState.UNREACHABLE,
        ),
    )

    private fun loadPreferences() {
        viewModelScope.launch {
            val prefs = appContext.vsUltraDataStore.data.first()
            val preset = runCatching {
                ThemePreset.valueOf(prefs[KEY_THEME] ?: ThemePreset.VSCODE_DARK.name)
            }.getOrDefault(ThemePreset.VSCODE_DARK)
            val pinEnabled = prefs[KEY_PIN_ENABLED] ?: false
            val privacy = prefs[KEY_PRIVACY] ?: false
            val modelId = prefs[KEY_MODEL] ?: "gemini-2.5-flash"
            val fabX = prefs[KEY_FAB_X] ?: 0.86f
            val fabY = prefs[KEY_FAB_Y] ?: 0.78f
            val fgKeepAlive = prefs[KEY_FG_KEEP_ALIVE] ?: false
            val desktopUa = prefs[KEY_DESKTOP_UA] ?: true
            val cpuWakeLock = prefs[KEY_CPU_WAKELOCK] ?: false
            val savedProfile = prefs[KEY_ACTIVE_PROFILE_ID]
            if (!savedProfile.isNullOrBlank() && _profiles.value.any { it.id == savedProfile }) {
                _activeProfileId.value = savedProfile
            }
            val pinConfigured = runCatching { !securePinPrefs.getString("pin_hash", null).isNullOrBlank() }.getOrDefault(false)
            _settings.value = AppSettingsState(
                themePreset = preset,
                pinLockEnabled = pinEnabled && pinConfigured,
                isPinConfigured = pinConfigured,
                privacyShieldEnabled = privacy,
                selectedModelId = modelId,
                fabXFraction = fabX,
                fabYFraction = fabY,
                foregroundKeepAliveEnabled = fgKeepAlive,
                desktopUserAgentEnabled = desktopUa,
                cpuWakeLockEnabled = cpuWakeLock,
            )
            if (fgKeepAlive) runtime.toggleForegroundKeepAlive(true)
            _isPinLocked.value = pinEnabled && pinConfigured
        }
    }

    fun onAuthUserChanged() {
        val user = runCatching { Firebase.auth.currentUser }.getOrNull()
        ownerSecurity.refreshAuthIdentity(cloudOwnerVerified = false)
        if (user != null) {
            syncFirebaseAccountAndWorkspaces()
        }
    }

    private fun syncFirebaseAccountAndWorkspaces() {
        if (!firestoreRepo.isAvailable) return
        val user = runCatching { Firebase.auth.currentUser }.getOrNull() ?: return
        val isBootstrapOwner = user.isEmailVerified &&
            user.email.equals(OwnerSecurityManager.TRUSTED_OWNER_EMAIL, ignoreCase = true)

        viewModelScope.launch {
            firestoreRepo.upsertUserAccount(
                email = user.email.orEmpty(),
                displayName = user.displayName ?: "Developer",
                role = if (isBootstrapOwner) "OWNER" else "USER",
                ownerVaultConfigured = ownerSecurity.state.value.isSecurityCodeConfigured,
            )

            firestoreRepo.observeUserAccount()
                .catch { /* logged by repository */ }
                .collect { account ->
                    val cloudOwner = account?.role == "OWNER"
                    ownerSecurity.refreshAuthIdentity(cloudOwnerVerified = cloudOwner)
                }
        }

        viewModelScope.launch {
            firestoreRepo.observeWorkspaces()
                .catch { /* logged by repository */ }
                .collect { docs ->
                    if (docs.isNotEmpty()) {
                        val merged = defaultUserProfiles().toMutableList()
                        docs.filter { it.environmentScope == EnvironmentScope.USER_FACING.name }.forEach { doc ->
                            val existingLive = _profiles.value.firstOrNull { it.id == doc.id }
                            val idx = merged.indexOfFirst { it.id == doc.id }
                            val mapped = (existingLive ?: ServerProfile(
                                id = doc.id,
                                name = doc.name,
                                url = doc.endpointUrl,
                                mode = runCatching { ConnectionMode.valueOf(doc.mode) }.getOrDefault(ConnectionMode.DIRECT_CODE_SERVER),
                                workspaceSlug = doc.workspaceSlug,
                                projectId = doc.projectId,
                                localhostPort = doc.localhostPort.toInt(),
                                runtimeKind = runCatching { LocalhostRuntimeKind.valueOf(doc.runtimeKind) }.getOrDefault(LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY),
                                workbenchKind = when (runCatching { ConnectionMode.valueOf(doc.mode) }.getOrDefault(ConnectionMode.DIRECT_CODE_SERVER)) {
                                    ConnectionMode.LOCAL_OFFICIAL_VSCODE -> WorkbenchKind.LOCAL_OFFICIAL_VSCODE
                                    ConnectionMode.GITHUB_CODESPACES -> WorkbenchKind.GITHUB_CODESPACES
                                    ConnectionMode.VSCODE_DEV -> WorkbenchKind.VSCODE_TUNNEL_WEB
                                    else -> when (doc.runtimeKind) {
                                        LocalhostRuntimeKind.LOCAL_OFFICIAL_VSCODE_CLI.name -> WorkbenchKind.LOCAL_OFFICIAL_VSCODE
                                        LocalhostRuntimeKind.EXTERNAL_TERMUX_CODE_SERVER.name -> WorkbenchKind.TERMUX_CODE_SERVER
                                        else -> WorkbenchKind.REMOTE_CODE_SERVER
                                    }
                                },
                                environmentScope = EnvironmentScope.USER_FACING,
                            )).copy(
                                name = doc.name,
                                url = doc.endpointUrl,
                                workspaceSlug = doc.workspaceSlug,
                                projectId = doc.projectId,
                            )
                            if (idx >= 0) merged[idx] = mapped else merged.add(mapped)
                        }
                        _profiles.value = merged
                    }
                }
        }

        viewModelScope.launch {
            firestoreRepo.observeBackupManifests()
                .catch { /* logged by repository */ }
                .collect { manifests -> _cloudBackupManifests.value = manifests }
        }
    }

    fun selectProfile(profileId: String) {
        _activeProfileId.value = profileId
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_ACTIVE_PROFILE_ID] = profileId } }
        storage.startWatchingUserWorkspace(activeProfile().workspaceSlug) {
            viewModelScope.launch { refreshFiles() }
        }
        refreshFiles()
    }

    fun addOrUpdateProfile(profile: ServerProfile) {
        val list = _profiles.value.toMutableList()
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(0, profile)
        _profiles.value = list
        _activeProfileId.value = profile.id
        storage.getUserWorkspaceDir(profile.workspaceSlug)
        refreshFiles()

        val activeUid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()
        if (!activeUid.isNullOrBlank()) {
            viewModelScope.launch {
                firestoreRepo.upsertWorkspaceRecord(
                    profile.id,
                    CloudWorkspaceDoc(
                        id = profile.id,
                        userId = activeUid,
                        workspaceSlug = profile.workspaceSlug,
                        name = profile.name,
                        mode = profile.mode.name,
                        endpointUrl = profile.url,
                        localhostPort = profile.localhostPort.toLong(),
                        runtimeKind = profile.runtimeKind.name,
                        environmentScope = EnvironmentScope.USER_FACING.name,
                        projectId = profile.projectId,
                    ),
                )
            }
        }
    }

    fun createLocalhostWorkspace(
        name: String,
        preferredDevPort: Int,
        slug: String,
        remoteWorkbenchUrl: String,
        remoteFolderPath: String,
        workbenchKind: WorkbenchKind,
        autoStartDevServer: Boolean,
    ) {
        viewModelScope.launch {
            val cleanSlug = storage.sanitizeSlug(slug)
            val meta = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, cleanSlug)
            val devPort = runtime.allocatePort(preferredDevPort, EnvironmentScope.USER_FACING)
            val tpl = KnowledgeDocs.getServerTemplates(devPort).first()
            val dir = storage.getUserWorkspaceDir(cleanSlug)
            tpl.files.forEach { (rel, content) ->
                val f = File(dir, rel)
                if (!f.exists()) {
                    f.parentFile?.mkdirs()
                    f.writeText(content)
                }
            }
            val apiRes = runtime.ensureWorkspaceApi(meta.workspaceId, cleanSlug, EnvironmentScope.USER_FACING)
            val apiPort = apiRes.getOrNull()?.port ?: 0
            if (autoStartDevServer) {
                runtime.startLocalWorkspaceServer(devPort, cleanSlug, meta.projectId, EnvironmentScope.USER_FACING, meta.workspaceId)
            }
            val wbUrl = when (workbenchKind) {
                WorkbenchKind.LOCAL_OFFICIAL_VSCODE -> remoteWorkbenchUrl.trim().ifBlank { "http://127.0.0.1:8080" }
                WorkbenchKind.VSCODE_TUNNEL_WEB -> remoteWorkbenchUrl.trim().ifBlank { "https://vscode.dev" }
                else -> remoteWorkbenchUrl.trim()
            }
            val resolvedMode = when (workbenchKind) {
                WorkbenchKind.LOCAL_OFFICIAL_VSCODE -> ConnectionMode.LOCAL_OFFICIAL_VSCODE
                WorkbenchKind.VSCODE_TUNNEL_WEB -> ConnectionMode.VSCODE_DEV
                WorkbenchKind.GITHUB_CODESPACES -> ConnectionMode.GITHUB_CODESPACES
                else -> ConnectionMode.DIRECT_CODE_SERVER
            }
            val resolvedRuntimeKind = when (workbenchKind) {
                WorkbenchKind.LOCAL_OFFICIAL_VSCODE -> LocalhostRuntimeKind.LOCAL_OFFICIAL_VSCODE_CLI
                WorkbenchKind.TERMUX_CODE_SERVER -> LocalhostRuntimeKind.EXTERNAL_TERMUX_CODE_SERVER
                WorkbenchKind.VSCODE_TUNNEL_WEB, WorkbenchKind.GITHUB_CODESPACES -> LocalhostRuntimeKind.REMOTE_CLOUD_IDE
                else -> LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY
            }
            val profile = ServerProfile(
                id = "srv_${System.currentTimeMillis().toString(36)}",
                name = name.ifBlank { "Workspace ($cleanSlug)" },
                url = wbUrl,
                mode = resolvedMode,
                workspaceSlug = cleanSlug,
                projectId = meta.projectId,
                workspaceId = meta.workspaceId,
                localhostPort = devPort,
                apiPort = apiPort,
                runtimeKind = resolvedRuntimeKind,
                workbenchKind = workbenchKind,
                remoteFolderPath = remoteFolderPath.trim(),
                requiresDevServer = autoStartDevServer,
                autoStartLocalhost = autoStartDevServer,
                environmentScope = EnvironmentScope.USER_FACING,
                runtimeState = when {
                    workbenchKind == WorkbenchKind.VSCODE_TUNNEL_WEB -> RuntimeLifecycleState.READY
                    workbenchKind == WorkbenchKind.LOCAL_OFFICIAL_VSCODE && runtime.officialInstaller.findInstalledBinary() == null ->
                        RuntimeLifecycleState.RUNTIME_MISSING
                    wbUrl.isBlank() && workbenchKind == WorkbenchKind.REMOTE_CODE_SERVER -> RuntimeLifecycleState.RUNTIME_MISSING
                    else -> RuntimeLifecycleState.UNREACHABLE
                },
            )
            addOrUpdateProfile(profile)
            pushNotification("success", "Workspace Created", "${profile.name} (API :$apiPort, Dev :$devPort)")
        }
    }

    fun installOfficialVsCodeCli(customUrl: String? = null) {
        viewModelScope.launch {
            val targetUrl = customUrl?.trim()?.takeIf { it.isNotBlank() }
                ?: runtime.officialInstaller.recommendedDownloadUrl()
            pushNotification(
                "info",
                "Official VS Code",
                "Downloading official Microsoft CLI (${runtime.officialInstaller.primaryAbi()})...",
            )
            runtime.officialInstaller.installFromTarGzUrl(targetUrl)
                .onSuccess { bin ->
                    val current = _profiles.value.firstOrNull { it.id == "srv_local_official_vscode" }
                    if (current != null) {
                        updateProfileInState(
                            current.copy(
                                runtimeState = RuntimeLifecycleState.STARTING,
                                lastError = null,
                            ),
                        )
                    }
                    pushNotification(
                        "success",
                        "Official VS Code Installed",
                        "${bin.name} ready (${bin.length() / 1024} KB). Tap Launch In App.",
                    )
                }
                .onFailure { err ->
                    pushNotification("error", "Official VS Code Install Failed", err.message ?: "Download failed")
                }
        }
    }

    fun isGitHubAuthenticated(): Boolean = gitHubService.getStoredToken().isNotBlank()

    fun updateProfileWorkbenchEndpoint(profileId: String, newWorkbenchUrl: String, remoteFolder: String) {
        val list = _profiles.value.toMutableList()
        val idx = list.indexOfFirst { it.id == profileId }
        if (idx >= 0) {
            val updated = list[idx].copy(
                url = newWorkbenchUrl.trim(),
                remoteFolderPath = remoteFolder.trim(),
                workbenchKind = WorkbenchKind.REMOTE_CODE_SERVER,
                runtimeKind = LocalhostRuntimeKind.REMOTE_SERVER_PRIMARY,
                runtimeState = RuntimeLifecycleState.UNREACHABLE,
            )
            addOrUpdateProfile(updated)
            _pendingLaunchVerification.value = null
            pushNotification("info", "Workbench URL Saved", "Tap Launch In App to verify ${updated.url}")
        }
    }

    fun clearLaunchVerification() {
        _pendingLaunchVerification.value = null
    }

    /**
     * Truthful launch orchestrator: NEVER reports launch success unless genuine Workbench passes HTTP verification.
     */
    fun launchProfileTruthfully(
        profile: ServerProfile,
        onAuthRequired: () -> Unit = {},
        onVerifiedReady: (WorkbenchLaunchVerification) -> Unit,
    ) {
        if (_isVerifyingLaunch.value) return
        viewModelScope.launch {
            _isVerifyingLaunch.value = true
            selectProfile(profile.id)
            updateProfileInState(profile.copy(runtimeState = RuntimeLifecycleState.STARTING))
            val verification = runtime.verifyAndPrepareWorkbenchLaunch(profile, gitHubService)
            updateProfileInState(verification.profile)
            _isVerifyingLaunch.value = false

            if (verification.workbenchVerified && verification.state == RuntimeLifecycleState.READY) {
                _pendingLaunchVerification.value = null
                pushNotification("success", "Workbench Ready", "${verification.profile.name} verified.")
                onVerifiedReady(verification)
            } else if (verification.state == RuntimeLifecycleState.AUTHENTICATION_REQUIRED &&
                verification.profile.workbenchKind == WorkbenchKind.GITHUB_CODESPACES
            ) {
                _pendingLaunchVerification.value = verification
                pushNotification("warning", "GitHub Sign-In Required", verification.summaryMessage.take(140))
                onAuthRequired()
            } else {
                _pendingLaunchVerification.value = verification
                pushNotification(
                    "warning",
                    verification.state.label,
                    verification.summaryMessage.take(140),
                )
            }
        }
    }

    private fun updateProfileInState(updated: ServerProfile) {
        val list = _profiles.value.toMutableList()
        val idx = list.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            list[idx] = updated
            _profiles.value = list
        }
    }

    fun startServerForProfile(profile: ServerProfile) {
        viewModelScope.launch {
            val meta = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, profile.workspaceSlug)
            val apiRes = runtime.ensureWorkspaceApi(meta.workspaceId, profile.workspaceSlug, EnvironmentScope.USER_FACING)
            val gwPort = runtime.ensureGatewayProxy()
            runtime.startLocalWorkspaceServer(profile.localhostPort, profile.workspaceSlug, profile.projectId, EnvironmentScope.USER_FACING, meta.workspaceId)
                .onSuccess { status ->
                    updateProfileInState(
                        profile.copy(
                            localhostPort = status.port,
                            apiPort = apiRes.getOrNull()?.port ?: profile.apiPort,
                            isHealthy = status.healthStatus == "HEALTHY",
                        ),
                    )
                    pushNotification("success", "Project Dev Server Running", "Dev :${status.port} • API :${apiRes.getOrNull()?.port ?: 0} • GW :$gwPort")
                }
                .onFailure { err ->
                    pushNotification("error", "Dev Server Failed", err.message ?: "Port bind error")
                }
        }
    }

    fun stopServerForProfile(profile: ServerProfile) {
        viewModelScope.launch {
            runtime.stopServer(profile.localhostPort)
            updateProfileInState(profile.copy(isHealthy = false))
            pushNotification("info", "Dev Server Stopped", "Closed port ${profile.localhostPort}")
        }
    }

    fun restartServerForProfile(profile: ServerProfile) {
        viewModelScope.launch {
            runtime.clearRuntimeErrors()
            runtime.restartServer(profile.localhostPort)
                .onSuccess { status ->
                    updateProfileInState(profile.copy(localhostPort = status.port, isHealthy = true))
                    pushNotification("success", "Dev Server Restarted", "Healthy on ${status.url}")
                }
                .onFailure { pushNotification("error", "Restart Failed", it.message ?: "Error") }
        }
    }

    fun probeProfile(profile: ServerProfile) {
        viewModelScope.launch {
            val verification = runtime.verifyAndPrepareWorkbenchLaunch(profile, gitHubService)
            updateProfileInState(verification.profile)
            pushNotification(
                if (verification.workbenchVerified) "success" else "warning",
                verification.state.label,
                verification.summaryMessage.take(120),
            )
        }
    }

    fun launchTermuxCodeServer(folderPath: String = ""): Intent? {
        if (!runtime.isTermuxInstalled()) {
            pushNotification("warning", "Termux Not Installed", "Install Termux & code-server on Android for device fallback.")
            return null
        }
        val dir = folderPath.ifBlank { storage.getUserWorkspaceDir(activeProfile().workspaceSlug).absolutePath }
        return runtime.buildTermuxCodeServerLaunchIntent(8080, dir)
    }

    // --- FILES ---
    fun refreshFiles() {
        val slug = activeProfile().workspaceSlug
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceFiles.value = storage.listWorkspaceFiles(EnvironmentScope.USER_FACING, slug)
        }
    }

    fun saveUserFile(relativePath: String, content: String) {
        storage.writeFile(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, relativePath, content)
        refreshFiles()
    }

    fun saveUserBinaryFile(relativePath: String, bytes: ByteArray) {
        storage.writeBinaryFile(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, relativePath, bytes)
        refreshFiles()
    }

    fun createUserFolder(relativePath: String) {
        storage.createDirectory(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, relativePath)
        refreshFiles()
    }

    fun renameUserFile(fromRel: String, toRel: String): Boolean {
        val ok = storage.renamePath(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, fromRel, toRel)
        refreshFiles()
        if (ok) pushNotification("success", "Renamed", "$fromRel -> $toRel")
        else pushNotification("error", "Rename Failed", "Could not rename $fromRel")
        return ok
    }

    fun searchFiles(query: String) {
        val slug = activeProfile().workspaceSlug
        viewModelScope.launch(Dispatchers.IO) {
            _searchResults.value = storage.searchWorkspaceFiles(EnvironmentScope.USER_FACING, slug, query)
        }
    }

    fun deleteUserFile(relativePath: String) {
        storage.deletePath(EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, relativePath)
        refreshFiles()
    }

    fun syncBidirectional() {
        val slug = activeProfile().workspaceSlug
        viewModelScope.launch(Dispatchers.IO) {
            val count = storage.syncLinkedProjectBidirectional("ai_internal_default", slug)
            _workspaceFiles.value = storage.listWorkspaceFiles(EnvironmentScope.USER_FACING, slug)
            pushNotification("success", "Workspace Sync", "Bidirectionally synced $count file(s).")
        }
    }

    // --- TERMINAL ---
    private fun initDefaultTerminals() {
        val dir = storage.getUserWorkspaceDir(activeProfile().workspaceSlug).absolutePath
        _terminals.value = listOf(
            TerminalSessionState(
                id = "term_user_1",
                title = "Shell #1",
                environment = TerminalEnvironment.USER_SHELL,
                workingDir = dir,
                lines = listOf(
                    TerminalOutputLine("init_1", "VS Shell Terminal ready. Try `ws-info`, `ws-ports`, `ws-files`, or POSIX sh commands."),
                ),
            ),
        )
    }

    fun addTerminalTab(env: TerminalEnvironment = TerminalEnvironment.USER_SHELL) {
        val count = _terminals.value.size + 1
        val id = "term_${System.currentTimeMillis()}"
        val scope = if (env == TerminalEnvironment.AI_INTERNAL) EnvironmentScope.INTERNAL_AI else EnvironmentScope.USER_FACING
        val slugOrId = if (scope == EnvironmentScope.INTERNAL_AI) "ai_internal_default" else activeProfile().workspaceSlug
        val dir = storage.baseDirFor(scope, slugOrId).absolutePath
        _terminals.value = _terminals.value + TerminalSessionState(id, "Shell #$count", env, dir)
        _activeTerminalId.value = id
    }

    fun closeTerminalTab(id: String) {
        if (_terminals.value.size <= 1) return
        val remaining = _terminals.value.filterNot { it.id == id }
        _terminals.value = remaining
        if (_activeTerminalId.value == id) {
            _activeTerminalId.value = remaining.first().id
        }
    }

    fun selectTerminalTab(id: String) {
        _activeTerminalId.value = id
    }

    fun runTerminalCommand(command: String, env: TerminalEnvironment = TerminalEnvironment.USER_SHELL) {
        val targetId = _activeTerminalId.value
        val scope = if (env == TerminalEnvironment.AI_INTERNAL) EnvironmentScope.INTERNAL_AI else EnvironmentScope.USER_FACING
        val slugOrId = if (scope == EnvironmentScope.INTERNAL_AI) "ai_internal_default" else activeProfile().workspaceSlug
        val baseDir = storage.baseDirFor(scope, slugOrId)
        val currentSession = _terminals.value.firstOrNull { it.id == targetId }
        val cwdFile = currentSession?.workingDir?.let { File(it) }?.takeIf { it.exists() && it.isDirectory } ?: baseDir

        appendTerminalLine(targetId, "$ $command", isError = false)
        val trimmed = command.trim()
        if (trimmed == "cd" || trimmed.startsWith("cd ")) {
            val targetRel = trimmed.removePrefix("cd").trim()
            val nextDir = if (targetRel.isEmpty() || targetRel == "~") baseDir else File(cwdFile, targetRel).canonicalFile
            val baseCanon = baseDir.canonicalPath
            if ((nextDir.canonicalPath == baseCanon || nextDir.canonicalPath.startsWith(baseCanon + File.separator)) && nextDir.isDirectory) {
                _terminals.value = _terminals.value.map { s -> if (s.id == targetId) s.copy(workingDir = nextDir.absolutePath) else s }
                appendTerminalLine(targetId, nextDir.absolutePath, isError = false)
            } else {
                appendTerminalLine(targetId, "cd: invalid or out-of-workspace directory: $targetRel", isError = true)
            }
            return
        }

        viewModelScope.launch {
            val res = runtime.executeCommand(command, scope, slugOrId, workingDirOverride = cwdFile)
            if (res.stdout.isNotBlank()) appendTerminalLine(targetId, res.stdout.trimEnd(), isError = false)
            if (res.stderr.isNotBlank()) appendTerminalLine(targetId, res.stderr.trimEnd(), isError = true)
            if (res.stdout.isBlank() && res.stderr.isBlank()) appendTerminalLine(targetId, "(exit ${res.exitCode})", isError = res.exitCode != 0)
            refreshFiles()
        }
    }

    private fun appendTerminalLine(sessionId: String, text: String, isError: Boolean) {
        _terminals.value = _terminals.value.map { s ->
            if (s.id == sessionId) {
                s.copy(lines = (s.lines + TerminalOutputLine("l_${System.nanoTime()}", text, isError)).takeLast(200))
            } else s
        }
    }

    // --- AI CHAT & SPRING RECOVERY ---
    fun setChatRole(role: ChatRole) { _activeChatRole.value = role }

    fun setAiMode(mode: AiExecutionMode) { _aiExecutionMode.value = mode }

    fun setSelectedModel(modelId: String) {
        _settings.value = _settings.value.copy(selectedModelId = modelId)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_MODEL] = modelId } }
    }

    fun sendChatPrompt(rawPrompt: String, targetScope: EnvironmentScope = EnvironmentScope.USER_FACING) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _isChatStreaming.value) return

        val taskId = "task_${System.currentTimeMillis()}"
        val slugOrId = if (targetScope == EnvironmentScope.INTERNAL_AI) "ai_internal_default" else activeProfile().workspaceSlug
        val cp = spring.startOrUpdateTask(
            taskId = taskId,
            projectId = activeProfile().projectId,
            workspaceId = slugOrId,
            scope = targetScope,
            summary = prompt.take(120),
            step = "Streaming AI response",
            phase = SpringPhase.EXECUTING,
            pendingOps = listOf("Generate solution", "Verify workspace"),
        )
        if (runCatching { Firebase.auth.currentUser }.getOrNull() != null) {
            viewModelScope.launch { firestoreRepo.saveSpringCheckpoint(cp) }
        }

        val userMsg = ChatMessage("u_${System.currentTimeMillis()}", "user", prompt)
        val assistantMsgId = "a_${System.currentTimeMillis() + 1}"
        val assistantPlaceholder = ChatMessage(
            id = assistantMsgId,
            role = "assistant",
            content = "",
            modelName = _settings.value.selectedModelId,
            isStreaming = true,
        )
        _chatMessages.value = _chatMessages.value + userMsg + assistantPlaceholder
        _isChatStreaming.value = true

        val filesSnapshot = storage.listWorkspaceFiles(targetScope, slugOrId)
            .take(30)
            .joinToString("\n") { "- ${it.relativePath} (${it.sizeBytes}B)" }

        chatJob?.cancel()
        chatJob = viewModelScope.launch {
            try {
                aiAgent.streamAssistantReply(
                    prompt = prompt,
                    role = _activeChatRole.value,
                    modelId = _settings.value.selectedModelId,
                    mode = _aiExecutionMode.value,
                    scope = targetScope,
                    workspaceSlugOrProjectId = slugOrId,
                    workspaceFileListSummary = filesSnapshot,
                    history = _chatMessages.value.dropLast(2),
                    taskId = taskId,
                    byokConfig = _byokConfig.value,
                    onStepExecuted = { step ->
                        _agentSteps.value = (_agentSteps.value + step).takeLast(20)
                        if (step.toolName == "launch_localhost_workspace") {
                            refreshLatestLocalSessionFromRegistry()
                        }
                    },
                    onPendingConfirmation = { conf -> _pendingConfirmation.value = conf },
                ).collect { accumulated ->
                    _chatMessages.value = _chatMessages.value.map {
                        if (it.id == assistantMsgId) it.copy(content = accumulated, isStreaming = true) else it
                    }
                }
                _chatMessages.value = _chatMessages.value.map {
                    if (it.id == assistantMsgId) it.copy(isStreaming = false) else it
                }
                spring.markCompleted(taskId, "Response finished")
                if (runCatching { Firebase.auth.currentUser }.getOrNull() != null) {
                    spring.activeCheckpoint.value?.let { firestoreRepo.saveSpringCheckpoint(it) }
                }
                refreshFiles()
            } catch (e: Exception) {
                _chatMessages.value = _chatMessages.value.map {
                    if (it.id == assistantMsgId) it.copy(content = e.localizedMessage ?: "AI stream error", isStreaming = false, isError = true) else it
                }
            } finally {
                _isChatStreaming.value = false
            }
        }
    }

    fun stopChatStream() {
        chatJob?.cancel()
        _isChatStreaming.value = false
        _chatMessages.value = _chatMessages.value.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
    }

    private fun loadByokConfig() {
        runCatching {
            val mk = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val p = EncryptedSharedPreferences.create(
                appContext, "vsultra_ai_byok", mk,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            _byokConfig.value = ByokProviderConfig(
                baseUrl = p.getString("base_url", "").orEmpty(),
                apiKey = p.getString("api_key", "").orEmpty(),
                modelName = p.getString("model_name", "gpt-4o").orEmpty(),
            )
        }
    }

    fun saveByokConfig(baseUrl: String, apiKey: String, modelName: String) {
        val clean = ByokProviderConfig(baseUrl.trim(), apiKey.trim(), modelName.trim().ifBlank { "gpt-4o" })
        _byokConfig.value = clean
        runCatching {
            val mk = MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val p = EncryptedSharedPreferences.create(
                appContext, "vsultra_ai_byok", mk,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            p.edit()
                .putString("base_url", clean.baseUrl)
                .putString("api_key", clean.apiKey)
                .putString("model_name", clean.modelName)
                .apply()
        }
        pushNotification("success", "Custom AI Saved", "Endpoint ${clean.baseUrl} (${clean.modelName})")
    }

    fun clearChatHistory() {
        _chatMessages.value = emptyList()
        _agentSteps.value = emptyList()
        runtime.clearRuntimeErrors()
    }

    fun saveProviderConfig(config: ProviderConfig) {
        providerConfigStore.saveProvider(config)
        pushNotification(
            "success",
            "Provider Saved",
            "${config.providerName} (${config.apiType.label}) stored in EncryptedSharedPreferences.",
        )
    }

    fun discoverAndAnalyzeModels(runLiveProbes: Boolean = true) {
        viewModelScope.launch {
            val analyzed = aiOrchestratorRouter.discoverAndAnalyzeAll(runLiveProbes = runLiveProbes)
            if (analyzed.isNotEmpty()) {
                pushNotification(
                    "success",
                    "AI Discovery Complete",
                    "Analyzed ${analyzed.size} models into model_knowledge_base.json.",
                )
            } else {
                pushNotification(
                    "info",
                    "AI Discovery",
                    aiDiscoveryStatus.value.summaryText,
                )
            }
        }
    }

    fun refreshDiscoveredModelsOnly() {
        viewModelScope.launch {
            val batch = modelDiscoveryManager.refreshModels(providerConfigStore.getEnabledConfiguredProviders())
            modelCapabilityAnalyzer.analyzeModels(
                models = batch.models,
                providersBySlot = providerConfigStore.getEnabledConfiguredProviders().associateBy { it.slot },
                runLiveProbes = false,
            )
            pushNotification(
                "success",
                "Models Refreshed",
                "Cached ${batch.models.size} model(s) in ai_models_catalog.json.",
            )
        }
    }

    fun fixTerminalErrorsWithAi(session: TerminalSessionState) {
        val tailLines = session.lines.takeLast(40).map { it.text }
        val prompt = codingPlaybookProvider.buildFixWithAiPrompt(tailLines, session.workingDir)
        _activeChatRole.value = ChatRole.DEBUGGER
        sendChatPrompt(
            rawPrompt = prompt,
            targetScope = if (session.environment == TerminalEnvironment.AI_INTERNAL) {
                EnvironmentScope.INTERNAL_AI
            } else {
                EnvironmentScope.USER_FACING
            },
        )
    }

    fun resumeSpringRecovery() {
        val cp = _interruptedSpring.value ?: return
        val recovered = spring.performAutonomousRecovery(cp)
        _interruptedSpring.value = null
        if (runCatching { Firebase.auth.currentUser }.getOrNull() != null) {
            viewModelScope.launch { firestoreRepo.saveSpringCheckpoint(recovered) }
        }
        pushNotification("success", "Spring Context Restored", recovered.discontinuityReason ?: "Resuming pending operations.")
        val remainingOps = recovered.pendingOperations.joinToString(", ").ifBlank { "verify workspace" }
        sendChatPrompt(
            "Resume interrupted task '${recovered.taskSummary}' from step '${recovered.currentStep}'. Completed keys: ${recovered.completedIdempotencyKeys.size}. Remaining: $remainingOps",
            recovered.environmentScope,
        )
    }

    fun dismissSpringRecovery() {
        val cp = _interruptedSpring.value ?: return
        spring.markCompleted(cp.taskId, "Dismissed by user")
        _interruptedSpring.value = null
    }

    fun invokeToolQuick(toolName: String, args: JSONObject = JSONObject()) {
        val taskId = spring.activeCheckpoint.value?.taskId ?: "quick_${System.currentTimeMillis()}"
        viewModelScope.launch {
            when (val out = aiTools.invokeTool(taskId, _agentSteps.value.size + 1, toolName, args, EnvironmentScope.USER_FACING, activeProfile().workspaceSlug, _aiExecutionMode.value)) {
                is ToolExecutionOutcome.Executed -> {
                    _agentSteps.value = (_agentSteps.value + out.step).takeLast(20)
                    refreshFiles()
                    pushNotification("info", "Tool: $toolName", out.output.take(120))
                }
                is ToolExecutionOutcome.NeedsConfirmation -> _pendingConfirmation.value = out.confirmation
                is ToolExecutionOutcome.Blocked -> pushNotification("warning", "Blocked", out.reason)
            }
        }
    }

    fun confirmPendingTool() {
        val pending = _pendingConfirmation.value ?: return
        _pendingConfirmation.value = null
        autonomousAgent.setPausedForApproval(false)
        viewModelScope.launch {
            val targetSlugOrId = pending.workspaceSlugOrProjectId.ifBlank { activeProfile().workspaceSlug }
            val out = aiTools.invokeTool(
                "conf_${System.currentTimeMillis()}",
                _agentSteps.value.size + 1,
                pending.toolName,
                JSONObject(pending.argsJson),
                pending.scope,
                targetSlugOrId,
                _aiExecutionMode.value,
                confirmedByUser = true,
            )
            if (out is ToolExecutionOutcome.Executed) {
                _agentSteps.value = (_agentSteps.value + out.step).takeLast(20)
                autonomousAgent.publishInspectorSnapshot()
                refreshFiles()
            }
        }
    }

    fun denyPendingTool() {
        _pendingConfirmation.value = null
        autonomousAgent.setPausedForApproval(false)
        autonomousAgent.publishInspectorSnapshot()
    }

    // --- AUTONOMOUS AGENT INSPECTOR ACTIONS ---
    fun runBuildDoctorAndFix(scope: EnvironmentScope = EnvironmentScope.USER_FACING) {
        val slug = if (scope == EnvironmentScope.INTERNAL_AI) "ai_internal_default" else activeProfile().workspaceSlug
        viewModelScope.launch(Dispatchers.IO) {
            val report = autonomousAgent.runBuildDoctorAndFix(scope, slug)
            pushNotification(
                if (report.ready) "success" else "warning",
                "Build Doctor",
                if (report.ready) "Environment verified & ready." else "${report.issues.size} issue(s) remaining.",
            )
        }
    }

    fun verifyLocalhostWithBrowser(portOrUrl: String = "8080") {
        viewModelScope.launch(Dispatchers.IO) {
            browserSubsystem.verifyLocalhostOrNavigate(portOrUrl).fold(
                onSuccess = { snap ->
                    autonomousAgent.publishInspectorSnapshot()
                    pushNotification(
                        if (snap.domReady) "success" else "warning",
                        "Browser Verify",
                        "${snap.url} HTTP ${snap.httpCode} • ${snap.title.ifBlank { "Checked" }}",
                    )
                },
                onFailure = { err ->
                    autonomousAgent.publishInspectorSnapshot()
                    pushNotification("warning", "Browser Verify", err.message ?: "Unreachable")
                },
            )
        }
    }

    fun importCustomSkillFromGitHub(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            autonomousAgent.importSkillFromUrl(url).fold(
                onSuccess = { meta ->
                    pushNotification("success", "Skill Imported", "${meta.title} (${meta.id})")
                },
                onFailure = { err ->
                    pushNotification("error", "Skill Import Failed", err.message ?: "Unable to fetch SKILL.md")
                },
            )
        }
    }

    fun loadSkillManually(skillId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val doc = autonomousAgent.loadSkill(skillId)
            if (doc != null) {
                pushNotification("info", "Skill Activated", doc.metadata.title)
            }
        }
    }

    // --- UNIFIED GITHUB KNOWLEDGE BRAIN & SECURITY AUDITOR ---
    fun syncGitHubKnowledgeRepositories(maxRepos: Int = 67) {
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = githubKnowledgeEngine.syncSeedRepositories(maxRepos = maxRepos)
            pushNotification(
                "success",
                "Shared Brain Synced",
                "Live: ${outcome.syncedLive} | 304 Cache: ${outcome.cachedNotModified} | Distilled Fallback: ${outcome.fallbackCount} (Parity ${outcome.parityHash})",
            )
        }
    }

    fun ingestCustomGitHubRepo(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            githubKnowledgeEngine.ingestCustomRepository(url).fold(
                onSuccess = { entry ->
                    pushNotification("success", "Repo Ingested", "${entry.owner}/${entry.repo} distilled & synced to Online + Offline AI.")
                },
                onFailure = { err ->
                    pushNotification("warning", "Repo Cached Offline", err.message ?: "Saved fallback entry")
                },
            )
        }
    }

    fun runWorkspaceSecurityAudit(scope: EnvironmentScope = EnvironmentScope.USER_FACING) {
        val slug = if (scope == EnvironmentScope.INTERNAL_AI) "ai_internal_default" else activeProfile().workspaceSlug
        viewModelScope.launch(Dispatchers.IO) {
            val report = githubKnowledgeEngine.runSecurityAndLanguageAudit(scope, slug)
            _latestAuditReport.value = report
            pushNotification(
                if (report.findings.isEmpty()) "success" else "warning",
                "Multi-Phase Audit Complete",
                "Scanned ${report.filesScanned} file(s): ${report.findings.size} finding(s) [Parity ${report.parityHash}]",
            )
        }
    }

    fun queryAgentMemory(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            autonomousAgent.queryMemory(query)
        }
    }

    fun runSelfUpgradeCycle() {
        viewModelScope.launch(Dispatchers.IO) {
            val res = autonomousAgent.runSelfUpgradeCycle("UI_INSPECTOR")
            pushNotification(
                if (res.generatedOrUpdatedCount > 0) "success" else "info",
                "Self-Upgrade Cycle",
                res.summary,
            )
        }
    }

    fun rollbackSkillEvolution(snapshotId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            autonomousAgent.rollbackEvolutionSnapshot(snapshotId).fold(
                onSuccess = { msg -> pushNotification("success", "Evolution Rollback", msg) },
                onFailure = { err -> pushNotification("error", "Rollback Blocked", err.message ?: "Failed") },
            )
        }
    }

    fun toggleSkillLock(skillId: String, locked: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (skillRegistry.setSkillUserLocked(skillId, locked)) {
                autonomousAgent.publishInspectorSnapshot()
                pushNotification(
                    "info",
                    if (locked) "Skill Locked" else "Skill Unlocked",
                    "Self-upgrade ${if (locked) "requires confirmation for" else "may update"} $skillId.",
                )
            }
        }
    }

    fun triggerBackgroundKnowledgeSync(requireWifi: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = knowledgeRefreshScheduler.runScheduledRefreshIfEligible(requireWifi = requireWifi, maxRepos = 15)
            if (res != null) {
                pushNotification(
                    "success",
                    "Background Brain Synced",
                    "Live: ${res.syncedLive}, ETag 304: ${res.cachedNotModified}, Offline: ${res.fallbackCount}",
                )
            } else {
                pushNotification("info", "Wi-Fi Knowledge Sync", "Waiting for unmetered Wi-Fi + idle.")
            }
        }
    }

    fun stopBackgroundProcess(processId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            backgroundProcessManager.stopProcess(processId)
            autonomousAgent.publishInspectorSnapshot()
        }
    }

    // --- GITHUB & CODESPACES ---
    fun connectGitHubPat(token: String) {
        viewModelScope.launch {
            gitHubService.verifyAndFetchUser(token)
                .onSuccess { user ->
                    _gitHubUsername.value = user
                    pushNotification("success", "GitHub Connected", "Signed in as @$user")
                    refreshGitHubData()
                }
                .onFailure { err ->
                    pushNotification("error", "GitHub Error", err.message ?: "Verification failed")
                }
        }
    }

    fun requestGitHubDeviceFlow(clientId: String) {
        deviceFlowJob?.cancel()
        deviceFlowJob = viewModelScope.launch {
            gitHubService.requestDeviceCode(clientId)
                .onSuccess { prompt ->
                    _deviceCodePrompt.value = prompt
                    pushNotification("info", "GitHub Device Flow", "Enter code ${prompt.userCode} at ${prompt.verificationUri}")
                    gitHubService.pollDeviceToken(clientId, prompt.deviceCode, prompt.intervalSec, prompt.expiresInSec)
                        .onSuccess { user ->
                            _deviceCodePrompt.value = null
                            _gitHubUsername.value = user
                            pushNotification("success", "GitHub Connected", "Signed in as @$user")
                            refreshGitHubData()
                        }
                        .onFailure { err ->
                            _deviceCodePrompt.value = null
                            pushNotification("error", "Device Flow", err.message ?: "Authorization failed")
                        }
                }
                .onFailure { pushNotification("error", "Device Flow", it.message ?: "Failed") }
        }
    }

    fun refreshGitHubData() {
        viewModelScope.launch {
            _isCodespacesLoading.value = true
            gitHubService.listRepositories().onSuccess { _gitHubRepos.value = it }
            gitHubService.listCodespaces()
                .onSuccess {
                    _codespaces.value = it
                    _codespacesStatusNote.value = "Loaded ${it.size} Codespace(s) for @${_gitHubUsername.value.ifBlank { "user" }}."
                }
                .onFailure {
                    _codespacesStatusNote.value = it.message ?: "Unable to fetch Codespaces"
                    pushNotification("warning", "Codespaces", it.message ?: "Unable to fetch Codespaces")
                }
            _isCodespacesLoading.value = false
        }
    }

    fun fetchCodespacesForRepoOrUrl(
        rawInput: String,
        onDirectUrlReady: (url: String, displayTitle: String) -> Unit = { _, _ -> },
    ) {
        viewModelScope.launch {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) {
                refreshGitHubData()
                return@launch
            }
            _isCodespacesLoading.value = true
            _codespacesStatusNote.value = "Parsing $trimmed..."
            when (val parsed = gitHubService.parseRepoOrCodespaceUrl(trimmed)) {
                null -> {
                    _codespacesStatusNote.value = "Enter a valid owner/repo, GitHub repo URL, or *.github.dev URL."
                }
                else -> when (parsed.kind) {
                    GitHubService.ParsedInputKind.REPOSITORY -> {
                        gitHubService.listRepoCodespaces(parsed.owner, parsed.repo)
                            .onSuccess { list ->
                                _codespaces.value = list
                                _codespacesStatusNote.value = "Found ${list.size} Codespace(s) for ${parsed.owner}/${parsed.repo}."
                            }
                            .onFailure { err ->
                                _codespacesStatusNote.value = err.message ?: "Repository Codespaces fetch failed."
                            }
                    }
                    GitHubService.ParsedInputKind.CODESPACE_DIRECT_URL -> {
                        _codespacesStatusNote.value = "Opening direct Codespace URL..."
                        onDirectUrlReady(parsed.directCodespaceUrl, parsed.codespaceName.ifBlank { "GitHub Codespace" })
                    }
                    GitHubService.ParsedInputKind.CODESPACE_NAME -> {
                        _codespacesStatusNote.value = "Starting Codespace ${parsed.codespaceName}..."
                        gitHubService.launchCodespaceAndWaitReady(parsed.codespaceName)
                            .onSuccess { ready ->
                                _codespacesStatusNote.value = "${ready.displayName} is Available."
                                onDirectUrlReady(ready.webUrl, ready.displayName)
                            }
                            .onFailure { err ->
                                _codespacesStatusNote.value = err.message ?: "Codespace startup failed."
                            }
                    }
                }
            }
            _isCodespacesLoading.value = false
        }
    }

    fun launchCodespaceAndOpen(
        cs: CodespaceRecord,
        onReady: (webUrl: String, displayName: String) -> Unit,
    ) {
        viewModelScope.launch {
            _isCodespacesLoading.value = true
            _codespacesStatusNote.value = "Preparing ${cs.displayName} (${cs.state})..."
            gitHubService.launchCodespaceAndWaitReady(cs.name)
                .onSuccess { ready ->
                    _codespacesStatusNote.value = "${ready.displayName} Ready."
                    _codespaces.value = _codespaces.value.map { if (it.name == ready.name) ready else it }
                    onReady(ready.webUrl, ready.displayName)
                }
                .onFailure { err ->
                    _codespacesStatusNote.value = err.message ?: "Failed to start ${cs.displayName}"
                    pushNotification("error", "Codespace Launch", err.message ?: "Error")
                }
            _isCodespacesLoading.value = false
        }
    }

    fun launchLocalCodeServerWorkspace(
        preferredPort: Int = 8080,
        mode: WorkspaceHubMode = WorkspaceHubMode.AI_LOCALHOST,
        onReady: (LocalCodeServerSession) -> Unit = {},
    ) {
        viewModelScope.launch {
            val profile = activeProfile()
            val slug = profile.workspaceSlug
            val session = runtime.startLocalCodeServerWorkspace(
                scope = EnvironmentScope.USER_FACING,
                workspaceSlug = slug,
                preferredPort = preferredPort,
                wakeLockEnabled = _settings.value.cpuWakeLockEnabled,
                mode = mode,
            )
            _localCodeServerSession.value = session
            pushNotification(
                if (session.httpReady) "success" else "warning",
                "${mode.label} :${session.port}",
                if (session.httpReady) {
                    "Official VS Code listening at ${session.workbenchUrl}"
                } else {
                    session.startupDiagnostics.ifBlank { "Port ${session.port} reserved (${session.hostFwdSpec})" }.take(140)
                },
            )
            onReady(session)
        }
    }

    fun refreshLatestLocalSessionFromRegistry() {
        val activeSlug = activeProfile().workspaceSlug
        val dir = storage.getUserWorkspaceDir(activeSlug).absolutePath
        val entry = runtime.registry.records.value.firstOrNull {
            it.workspaceSlug == activeSlug && it.role == RuntimePortRole.WORKBENCH && it.endpointUrl.startsWith("http://127.0.0.1:")
        } ?: return
        _localCodeServerSession.value = LocalCodeServerSession(
            port = entry.allocatedPort,
            workspaceSlug = activeSlug,
            workspaceDir = dir,
            workbenchUrl = entry.endpointUrl,
            launchCommand = runtime.buildCodeServerCommand(entry.allocatedPort, dir),
            isCodeServerBinaryRunning = entry.state == RuntimeLifecycleState.READY,
            hostFwdSpec = runtime.buildQemuHostFwdSpec(entry.allocatedPort),
            mode = WorkspaceHubMode.AI_LOCALHOST,
        )
    }

    fun startOrStopCodespace(cs: CodespaceRecord, start: Boolean) {
        viewModelScope.launch {
            val res = if (start) gitHubService.startCodespace(cs.name) else gitHubService.stopCodespace(cs.name)
            res.onSuccess {
                pushNotification("success", "Codespace Updated", "${cs.displayName}: $it")
                refreshGitHubData()
            }.onFailure {
                pushNotification("error", "Codespace Action Failed", it.message ?: "Error")
            }
        }
    }

    fun disconnectGitHub() {
        gitHubService.disconnect()
        _gitHubUsername.value = ""
        _gitHubRepos.value = emptyList()
        _codespaces.value = emptyList()
        _codespacesStatusNote.value = null
    }

    // --- OWNER SECURITY & SEPARATED BACKUPS ---
    fun enrollOwnerSecurityCode(code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            ownerSecurity.enrollSecurityCode(code.toCharArray())
                .onSuccess { (saltB64, verifierHash) ->
                    val user = Firebase.auth.currentUser
                    firestoreRepo.upsertUserAccount(
                        email = user?.email.orEmpty(),
                        displayName = user?.displayName ?: "Owner",
                        role = "OWNER",
                        ownerVaultConfigured = true,
                        ownerSaltB64 = saltB64,
                        ownerVerifierHash = verifierHash,
                    )
                    pushNotification("success", "Owner Security Configured", "PBKDF2 + AES-256-GCM vault initialized.")
                }
                .onFailure { err ->
                    pushNotification("error", "Security Setup Error", err.message ?: "Failed")
                }
        }
    }

    fun lockOwnerSession() {
        ownerSecurity.lockSession()
        pushNotification("info", "Owner Vault Locked", "Security Code session cleared from memory.")
    }

    fun createOrdinaryBackup() {
        viewModelScope.launch(Dispatchers.IO) {
            backupManager.createOrdinaryBackup()
                .onSuccess { summary ->
                    loadByokConfig()
        viewModelScope.launch(Dispatchers.IO) { refreshBackups() }
                    if (runCatching { Firebase.auth.currentUser }.getOrNull() != null) {
                        firestoreRepo.saveBackupManifest(
                            backupId = summary.packageId,
                            packageType = "ORDINARY_BACKUP",
                            sha256Checksum = summary.sha256Checksum,
                            includedCount = summary.includedFilesCount,
                            excludedCount = summary.excludedItemsCount,
                            encryptedInternalIncluded = false,
                            summaryNote = summary.note,
                        )
                    }
                    pushNotification("success", "Ordinary Backup Ready", summary.note)
                }
                .onFailure { pushNotification("error", "Backup Error", it.message ?: "Failed") }
        }
    }

    fun createOwnerInternalBackup(securityCode: String) {
        viewModelScope.launch(Dispatchers.IO) {
            backupManager.createOwnerInternalEncryptedBackup(securityCode.toCharArray())
                .onSuccess { summary ->
                    loadByokConfig()
        viewModelScope.launch(Dispatchers.IO) { refreshBackups() }
                    firestoreRepo.saveBackupManifest(
                        backupId = summary.packageId,
                        packageType = "OWNER_INTERNAL_ENCRYPTED_BACKUP",
                        sha256Checksum = summary.sha256Checksum,
                        includedCount = summary.includedFilesCount,
                        excludedCount = summary.excludedItemsCount,
                        encryptedInternalIncluded = true,
                        summaryNote = summary.note,
                    )
                    pushNotification("success", "Owner Encrypted Backup Ready", summary.note)
                }
                .onFailure { pushNotification("error", "Owner Backup Blocked", it.message ?: "Failed") }
        }
    }

    fun restoreBackup(summary: BackupPackageSummary, policy: RestoreConflictPolicy, securityCode: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            backupManager.restoreBackup(File(summary.filePath), policy, securityCode?.toCharArray())
                .onSuccess { count ->
                    refreshFiles()
                    pushNotification("success", "Restore Complete", "Restored $count file(s) using ${policy.label}.")
                }
                .onFailure { pushNotification("error", "Restore Rejected", it.message ?: "Invalid Security Code or payload") }
        }
    }

    fun refreshBackups() { _backups.value = backupManager.listBackups() }

    // --- SETTINGS ---
    fun setThemePreset(preset: ThemePreset) {
        _settings.value = _settings.value.copy(themePreset = preset)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_THEME] = preset.name } }
    }

    fun enrollAppPin(pin: String) {
        val clean = pin.trim()
        require(clean.length >= 4) { "PIN must be at least 4 characters." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = salt.joinToString("") { "%02x".format(it) }
        val hash = sha256Pin(saltHex, clean)
        securePinPrefs.edit().putString("pin_salt", saltHex).putString("pin_hash", hash).apply()
        _settings.value = _settings.value.copy(pinLockEnabled = true, isPinConfigured = true)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_PIN_ENABLED] = true } }
        pushNotification("success", "App Lock Enabled", "PIN configured and encrypted.")
    }

    fun setPinLockEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(pinLockEnabled = enabled)
        if (!enabled) _isPinLocked.value = false
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_PIN_ENABLED] = enabled } }
    }

    fun unlockPin(pin: String = ""): Boolean {
        val now = System.currentTimeMillis()
        val lockoutUntil = runCatching { securePinPrefs.getLong("pin_lockout_until", 0L) }.getOrDefault(0L)
        if (now < lockoutUntil) {
            val sec = ((lockoutUntil - now) / 1000L).coerceAtLeast(1L)
            pushNotification("error", "App Lock Cooldown", "Too many failed attempts. Wait ${sec}s.")
            return false
        }
        val storedSalt = runCatching { securePinPrefs.getString("pin_salt", null) }.getOrNull()
        val storedHash = runCatching { securePinPrefs.getString("pin_hash", null) }.getOrNull()
        if (storedSalt.isNullOrBlank() || storedHash.isNullOrBlank()) {
            _isPinLocked.value = false
            return true
        }
        val candidateHash = sha256Pin(storedSalt, pin.trim())
        val ok = MessageDigest.isEqual(candidateHash.toByteArray(Charsets.UTF_8), storedHash.toByteArray(Charsets.UTF_8))
        if (ok) {
            runCatching { securePinPrefs.edit().putInt("pin_fails", 0).putLong("pin_lockout_until", 0L).apply() }
            _isPinLocked.value = false
        } else {
            runCatching {
                val fails = securePinPrefs.getInt("pin_fails", 0) + 1
                val nextLock = if (fails >= 5) now + 60_000L else 0L
                securePinPrefs.edit().putInt("pin_fails", fails).putLong("pin_lockout_until", nextLock).apply()
            }
        }
        return ok
    }

    private fun sha256Pin(saltHex: String, pin: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$saltHex:$pin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun setPrivacyShieldEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(privacyShieldEnabled = enabled)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_PRIVACY] = enabled } }
    }

    fun setForegroundKeepAlive(enabled: Boolean) {
        _settings.value = _settings.value.copy(foregroundKeepAliveEnabled = enabled)
        runtime.toggleForegroundKeepAlive(enabled)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_FG_KEEP_ALIVE] = enabled } }
    }

    fun setCpuWakeLockEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(cpuWakeLockEnabled = enabled)
        val currentPort = _localCodeServerSession.value?.port ?: 8080
        if (enabled && !LocalWorkspaceService.serviceState.value.isRunning) {
            LocalWorkspaceService.start(appContext, currentPort, "Local Workspace", wakeLockEnabled = true)
        } else {
            LocalWorkspaceService.setWakeLockEnabled(appContext, enabled)
        }
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_CPU_WAKELOCK] = enabled } }
    }

    fun setDesktopUserAgentEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(desktopUserAgentEnabled = enabled)
        viewModelScope.launch { appContext.vsUltraDataStore.edit { it[KEY_DESKTOP_UA] = enabled } }
    }

    fun saveFabPosition(xFrac: Float, yFrac: Float) {
        _settings.value = _settings.value.copy(fabXFraction = xFrac, fabYFraction = yFrac)
        viewModelScope.launch {
            appContext.vsUltraDataStore.edit {
                it[KEY_FAB_X] = xFrac
                it[KEY_FAB_Y] = yFrac
            }
        }
    }

    fun pushNotification(severity: String, title: String, detail: String) {
        val item = NotificationItem("n_${System.nanoTime()}", severity, title, detail)
        _notifications.value = (listOf(item) + _notifications.value).take(25)
    }

    override fun onCleared() {
        super.onCleared()
        storage.stopWatching()
        backgroundProcessManager.stopAll()
        runtime.shutdownAll()
    }

    companion object {
        private val KEY_THEME = stringPreferencesKey("theme_preset")
        private val KEY_PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        private val KEY_PRIVACY = booleanPreferencesKey("privacy_shield")
        private val KEY_MODEL = stringPreferencesKey("selected_model")
        private val KEY_FAB_X = floatPreferencesKey("fab_x")
        private val KEY_FAB_Y = floatPreferencesKey("fab_y")
        private val KEY_FG_KEEP_ALIVE = booleanPreferencesKey("fg_keep_alive")
        private val KEY_DESKTOP_UA = booleanPreferencesKey("desktop_user_agent")
        private val KEY_CPU_WAKELOCK = booleanPreferencesKey("cpu_wakelock")
        private val KEY_ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
    }
}
