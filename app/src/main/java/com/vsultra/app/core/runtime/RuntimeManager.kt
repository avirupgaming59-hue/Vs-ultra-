package com.vsultra.app.core.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LocalCodeServerSession
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.LocalhostRuntimeKind
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.RuntimePortRole
import com.vsultra.app.domain.RuntimeRegistryEntry
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkbenchLaunchVerification
import com.vsultra.app.domain.WorkspaceHubMode
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.InputStream
import java.net.URLEncoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class TerminalExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
)

class RuntimeManager(
    private val context: Context,
    private val storage: InternalStorageManager,
) {
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val devServers = ConcurrentHashMap<Int, EmbeddedHttpServer>()
    private val workspaceApis = ConcurrentHashMap<String, WorkspaceApiServer>()
    private val workbenchServers = ConcurrentHashMap<String, EmbeddedWorkbenchServer>()
    private val workspaceDevPorts = ConcurrentHashMap<String, Int>()
    private val codeServerProcesses = ConcurrentHashMap<Int, Process>()
    private var gatewayProxy: LocalGatewayProxy? = null

    val registry = PersistedRuntimeRegistry(storage)

    private val processSemaphore = Semaphore(permits = 4)
    private val reservedPorts = setOf(8085) // Reserved for Firebase Emulator
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private val _recentRuntimeErrors = CopyOnWriteArrayList<String>()
    fun getRecentRuntimeErrors(): List<String> = _recentRuntimeErrors.toList()
    fun recordRuntimeError(source: String, detail: String) {
        _recentRuntimeErrors.add("[${System.currentTimeMillis()}] [$source] ${detail.take(260)}")
        while (_recentRuntimeErrors.size > 40) {
            _recentRuntimeErrors.removeAt(0)
        }
    }
    fun clearRuntimeErrors() { _recentRuntimeErrors.clear() }

    private val _serverStatuses = MutableStateFlow<Map<Int, LocalServerStatus>>(emptyMap())
    val serverStatuses: StateFlow<Map<Int, LocalServerStatus>> = _serverStatuses.asStateFlow()

    fun isPortAvailable(port: Int): Boolean {
        if (port < 1024 || port > 65535 || port in reservedPorts) return false
        if (devServers.containsKey(port)) return false
        if (workspaceApis.values.any { it.port == port }) return false
        if (workbenchServers.values.any { it.port == port }) return false
        if (gatewayProxy?.port == port) return false
        return try {
            ServerSocket(port).use { true }
        } catch (_: Exception) {
            false
        }
    }

    fun allocatePort(
        preferredPort: Int,
        scope: EnvironmentScope,
        role: RuntimePortRole = RuntimePortRole.PROJECT_DEV_SERVER,
    ): Int {
        val defaultStart = when {
            scope == EnvironmentScope.INTERNAL_AI && role == RuntimePortRole.WORKSPACE_API -> 9300
            scope == EnvironmentScope.INTERNAL_AI -> 9100
            role == RuntimePortRole.WORKSPACE_API -> 9200
            role == RuntimePortRole.GATEWAY_PROXY -> 8900
            role == RuntimePortRole.WORKBENCH -> 8080
            else -> 8100
        }
        val candidateBase = if (preferredPort in 1024..65535 && preferredPort !in reservedPorts) {
            preferredPort
        } else {
            defaultStart
        }
        if (isPortAvailable(candidateBase)) return candidateBase
        var candidate = maxOf(defaultStart, candidateBase + 1)
        while (candidate <= 65000) {
            if (isPortAvailable(candidate)) return candidate
            candidate++
        }
        return ServerSocket(0).use { it.localPort }
    }

    suspend fun ensureWorkspaceApi(
        workspaceId: String,
        workspaceSlug: String,
        scope: EnvironmentScope,
    ): Result<WorkspaceApiServer> = withContext(Dispatchers.IO) {
        val existing = workspaceApis[workspaceId]
        if (existing != null && existing.isRunning()) {
            return@withContext Result.success(existing)
        }
        val persistedPort = registry.findPreferredPort(workspaceId, RuntimePortRole.WORKSPACE_API) ?: 0
        val port = allocatePort(persistedPort, scope, RuntimePortRole.WORKSPACE_API)
        val api = WorkspaceApiServer(
            port = port,
            workspaceId = workspaceId,
            workspaceSlug = workspaceSlug,
            environmentScope = scope,
            storage = storage,
            commandRunner = { cmd -> executeCommand(cmd, scope, workspaceSlug) },
            scope = runtimeScope,
        )
        api.start().fold(
            onSuccess = { boundPort ->
                workspaceApis[workspaceId] = api
                val health = probeEndpoint("http://127.0.0.1:$boundPort/health")
                registry.upsert(
                    RuntimeRegistryEntry(
                        runtimeId = "rt_api_$workspaceId",
                        workspaceId = workspaceId,
                        serverId = "api_$workspaceId",
                        workspaceSlug = workspaceSlug,
                        environmentScope = scope,
                        role = RuntimePortRole.WORKSPACE_API,
                        allocatedPort = boundPort,
                        endpointUrl = "http://127.0.0.1:$boundPort",
                        state = if (health.first) RuntimeLifecycleState.RUNNING else RuntimeLifecycleState.CRASHED,
                        lastHealthCode = if (health.first) 200 else 0,
                        recentLogs = api.logs.toList(),
                    ),
                )
                refreshStatuses()
                Result.success(api)
            },
            onFailure = { err ->
                registry.upsert(
                    RuntimeRegistryEntry(
                        runtimeId = "rt_api_$workspaceId",
                        workspaceId = workspaceId,
                        serverId = "api_$workspaceId",
                        workspaceSlug = workspaceSlug,
                        environmentScope = scope,
                        role = RuntimePortRole.WORKSPACE_API,
                        allocatedPort = port,
                        endpointUrl = "http://127.0.0.1:$port",
                        state = RuntimeLifecycleState.CRASHED,
                        lastError = err.message,
                    ),
                )
                Result.failure(err)
            },
        )
    }

    suspend fun ensureGatewayProxy(): Int = withContext(Dispatchers.IO) {
        val cur = gatewayProxy
        if (cur != null && cur.isRunning()) {
            if (System.currentTimeMillis() - cur.tokenIssuedAtMs > 3_000_000L) {
                cur.rotateToken()
            }
            return@withContext cur.port
        }
        val persistedPort = registry.findPreferredPort("gateway_global", RuntimePortRole.GATEWAY_PROXY) ?: 8900
        val port = allocatePort(persistedPort, EnvironmentScope.USER_FACING, RuntimePortRole.GATEWAY_PROXY)
        val proxy = LocalGatewayProxy(
            port = port,
            devPortLookup = { wsId -> workspaceDevPorts[wsId] },
            scope = runtimeScope,
        )
        proxy.start().getOrNull()?.let { bound ->
            gatewayProxy = proxy
            registry.upsert(
                RuntimeRegistryEntry(
                    runtimeId = "rt_gateway",
                    workspaceId = "gateway_global",
                    serverId = "gateway_proxy",
                    workspaceSlug = "system-gateway",
                    environmentScope = EnvironmentScope.USER_FACING,
                    role = RuntimePortRole.GATEWAY_PROXY,
                    allocatedPort = bound,
                    endpointUrl = "http://127.0.0.1:$bound",
                    state = RuntimeLifecycleState.RUNNING,
                    lastHealthCode = 200,
                    recentLogs = proxy.logs.toList(),
                ),
            )
            return@withContext bound
        }
        0
    }

    suspend fun ensureBuiltinWorkbenchServer(
        workspaceId: String,
        workspaceSlug: String,
        scope: EnvironmentScope,
        preferredPort: Int = 8080,
    ): Result<EmbeddedWorkbenchServer> = withContext(Dispatchers.IO) {
        val meta = storage.ensureWorkspaceRegistered(scope, workspaceSlug)
        val resolvedWsId = workspaceId.ifBlank { meta.workspaceId }
        val existing = workbenchServers[resolvedWsId]
        if (existing != null && existing.isRunning()) {
            return@withContext Result.success(existing)
        }
        ensureWorkspaceApi(resolvedWsId, workspaceSlug, scope)
        ensureGatewayProxy()
        val workspaceDir = storage.baseDirFor(scope, workspaceSlug)
        val persistedPort = registry.findPreferredPort(resolvedWsId, RuntimePortRole.WORKBENCH)
        val candidatePreferred = when {
            preferredPort in 1024..65535 -> preferredPort
            persistedPort != null -> persistedPort
            else -> 8080
        }
        val port = scanFreeLocalPort(preferredPort = candidatePreferred, rangeStart = 8080, rangeEnd = 8899)
        val wb = EmbeddedWorkbenchServer(
            context = context.applicationContext,
            port = port,
            workspaceId = resolvedWsId,
            workspaceSlug = workspaceSlug,
            workspaceDirPath = workspaceDir.absolutePath,
            environmentScope = scope,
            apiServerLookup = { workspaceApis[resolvedWsId] },
            devPortLookup = { workspaceDevPorts[resolvedWsId] },
            scope = runtimeScope,
        )
        wb.start().fold(
            onSuccess = { boundPort ->
                workbenchServers[resolvedWsId] = wb
                val health = probeEndpoint("http://127.0.0.1:$boundPort/health")
                registry.upsert(
                    RuntimeRegistryEntry(
                        runtimeId = "rt_wb_$resolvedWsId",
                        workspaceId = resolvedWsId,
                        serverId = "workbench_$resolvedWsId",
                        workspaceSlug = workspaceSlug,
                        environmentScope = scope,
                        role = RuntimePortRole.WORKBENCH,
                        allocatedPort = boundPort,
                        endpointUrl = "http://127.0.0.1:$boundPort",
                        state = if (health.first) RuntimeLifecycleState.READY else RuntimeLifecycleState.CRASHED,
                        lastHealthCode = if (health.first) 200 else 0,
                        recentLogs = wb.logs.toList(),
                    ),
                )
                refreshStatuses()
                Result.success(wb)
            },
            onFailure = { err ->
                recordRuntimeError("BuiltinWorkbench", err.message ?: "Failed to bind port $port")
                Result.failure(err)
            },
        )
    }

    suspend fun startLocalWorkspaceServer(
        preferredPort: Int,
        workspaceSlug: String,
        projectId: String,
        scope: EnvironmentScope,
        workspaceId: String = "ws_${storage.sanitizeSlug(workspaceSlug)}",
    ): Result<LocalServerStatus> = withContext(Dispatchers.IO) {
        val meta = storage.ensureWorkspaceRegistered(scope, workspaceSlug)
        val resolvedWsId = if (workspaceId.isBlank()) meta.workspaceId else workspaceId
        val targetDir = storage.baseDirFor(scope, workspaceSlug)

        // Reuse already running server for this same workspace
        val runningForWsPort = workspaceDevPorts[resolvedWsId]
        val alreadyRunning = runningForWsPort?.let { devServers[it] }
        if (alreadyRunning != null && alreadyRunning.isRunning()) {
            val probe = probeEndpoint("http://127.0.0.1:${alreadyRunning.port}/health")
            val status = buildDevStatus(alreadyRunning, probe.first)
            refreshStatuses()
            return@withContext Result.success(status)
        }

        val persistedPort = registry.findPreferredPort(resolvedWsId, RuntimePortRole.PROJECT_DEV_SERVER)
        val candidatePreferred = when {
            preferredPort in 1024..65535 -> preferredPort
            persistedPort != null -> persistedPort
            else -> 8100
        }
        val port = allocatePort(candidatePreferred, scope, RuntimePortRole.PROJECT_DEV_SERVER)

        val server = EmbeddedHttpServer(
            port = port,
            workspaceSlug = workspaceSlug,
            projectId = projectId,
            environmentScope = scope,
            workspaceDir = targetDir,
            scope = runtimeScope,
        )
        server.start().fold(
            onSuccess = { boundPort ->
                devServers[boundPort] = server
                workspaceDevPorts[resolvedWsId] = boundPort
                val probe = probeEndpoint("http://127.0.0.1:$boundPort/health")
                val state = if (probe.first) RuntimeLifecycleState.RUNNING else RuntimeLifecycleState.CRASHED
                registry.upsert(
                    RuntimeRegistryEntry(
                        runtimeId = "rt_dev_$resolvedWsId",
                        workspaceId = resolvedWsId,
                        serverId = projectId,
                        workspaceSlug = workspaceSlug,
                        environmentScope = scope,
                        role = RuntimePortRole.PROJECT_DEV_SERVER,
                        allocatedPort = boundPort,
                        endpointUrl = "http://127.0.0.1:$boundPort",
                        state = state,
                        lastHealthCode = if (probe.first) 200 else 0,
                        recentLogs = server.logs.toList(),
                    ),
                )
                refreshStatuses()
                Result.success(buildDevStatus(server, probe.first))
            },
            onFailure = { err ->
                registry.upsert(
                    RuntimeRegistryEntry(
                        runtimeId = "rt_dev_$resolvedWsId",
                        workspaceId = resolvedWsId,
                        serverId = projectId,
                        workspaceSlug = workspaceSlug,
                        environmentScope = scope,
                        role = RuntimePortRole.PROJECT_DEV_SERVER,
                        allocatedPort = port,
                        endpointUrl = "http://127.0.0.1:$port",
                        state = RuntimeLifecycleState.CRASHED,
                        lastError = err.message,
                    ),
                )
                Result.failure(err)
            },
        )
    }

    suspend fun startAiInternalRuntime(projectId: String = "ai_internal_default"): Pair<Int, Int> {
        val meta = storage.ensureInternalAiProject(projectId)
        val apiRes = ensureWorkspaceApi(meta.workspaceId, projectId, EnvironmentScope.INTERNAL_AI)
        val devRes = startLocalWorkspaceServer(9100, projectId, meta.projectId, EnvironmentScope.INTERNAL_AI, meta.workspaceId)
        return (apiRes.getOrNull()?.port ?: 0) to (devRes.getOrNull()?.port ?: 0)
    }

    /**
     * Truthful preflight verification before launching a genuine VS Code Workbench in WebView.
     * Separates Workspace API, Project Dev Server, Gateway Proxy, and Genuine Workbench verification.
     */
    suspend fun verifyAndPrepareWorkbenchLaunch(
        profile: ServerProfile,
        gitHubService: GitHubService,
    ): WorkbenchLaunchVerification = withContext(Dispatchers.IO) {
        val logs = mutableListOf<String>()
        val meta = storage.ensureWorkspaceRegistered(profile.environmentScope, profile.workspaceSlug)
        val wsId = profile.workspaceId.ifBlank { meta.workspaceId }
        logs += "1. Workspace registered: id=$wsId dir=${meta.rootPath}"

        // Step 2: Start isolated Workspace Management API (P_api) + Secure Gateway (P_gw)
        val apiRes = ensureWorkspaceApi(wsId, profile.workspaceSlug, profile.environmentScope)
        val apiPort = apiRes.getOrNull()?.port ?: 0
        val apiHealthy = apiPort > 0 && probeEndpoint("http://127.0.0.1:$apiPort/health").first
        val gatewayPort = ensureGatewayProxy()
        logs += "2. Isolated Workspace API port=$apiPort healthy=$apiHealthy | Gateway port=$gatewayPort"

        // Step 3: Start & independently health-check Project Dev Server (P_dev) if required
        var devPort = profile.localhostPort
        var devHealthy = false
        if (profile.requiresDevServer && profile.environmentScope == EnvironmentScope.USER_FACING) {
            val devRes = startLocalWorkspaceServer(
                preferredPort = profile.localhostPort,
                workspaceSlug = profile.workspaceSlug,
                projectId = profile.projectId,
                scope = profile.environmentScope,
                workspaceId = wsId,
            )
            devRes.onSuccess { status ->
                devPort = status.port
                devHealthy = status.healthStatus == "HEALTHY"
                logs += "3. Project Dev Server port=$devPort health=${status.healthStatus} (role=PROJECT_DEV_SERVER)"
            }.onFailure { err ->
                logs += "3. Project Dev Server crashed: ${err.message}"
                return@withContext WorkbenchLaunchVerification(
                    profile = profile.copy(runtimeState = RuntimeLifecycleState.CRASHED, lastError = err.message),
                    state = RuntimeLifecycleState.CRASHED,
                    workspaceId = wsId,
                    workspaceDirPath = meta.rootPath,
                    targetWorkbenchUrl = profile.url,
                    workbenchVerified = false,
                    apiPort = apiPort,
                    apiHealthy = apiHealthy,
                    devServerPort = devPort,
                    devServerHealthy = false,
                    gatewayPort = gatewayPort,
                    summaryMessage = "Project dev server failed to start: ${err.message}",
                    remediationSteps = listOf(
                        "Inspect runtime logs in Terminal tab.",
                        "Use Safe Restart to reallocate a collision-free port.",
                    ),
                    diagnosticLogs = logs,
                )
            }
        }

        // Step 4: Verify Genuine VS Code Workbench depending on WorkbenchKind (NEVER confuse Dev Server with Workbench!)
        when (profile.workbenchKind) {
            WorkbenchKind.BUILTIN_INAPP_WORKBENCH -> {
                val wbRes = ensureBuiltinWorkbenchServer(
                    workspaceId = wsId,
                    workspaceSlug = profile.workspaceSlug,
                    scope = profile.environmentScope,
                    preferredPort = 8080,
                )
                val wb = wbRes.getOrElse { err ->
                    logs += "4. Built-in Web Workbench failed to start: ${err.message}"
                    recordWorkbenchRegistry(wsId, profile, "", RuntimeLifecycleState.CRASHED, 0, err.message, logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.CRASHED, lastError = err.message),
                        state = RuntimeLifecycleState.CRASHED,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = "",
                        workbenchVerified = false,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = "Built-in Web Workbench failed to start: ${err.message}",
                        remediationSteps = listOf("Retry launch to reallocate a collision-free loopback port."),
                        diagnosticLogs = logs,
                    )
                }
                val targetUrl = wb.buildLaunchUrl(profile.remoteFolderPath.ifBlank { meta.rootPath })
                val probe = WorkbenchVerifier.verifyEndpoint(targetUrl, WorkbenchKind.BUILTIN_INAPP_WORKBENCH)
                logs += "4. Built-in Web Workbench listening on 127.0.0.1:${wb.port} -> ${probe.state.label} (${probe.detectedSignature})"
                recordWorkbenchRegistry(wsId, profile, targetUrl, RuntimeLifecycleState.READY, probe.httpCode, null, logs)
                return@withContext WorkbenchLaunchVerification(
                    profile = profile.copy(
                        url = targetUrl,
                        apiPort = apiPort,
                        localhostPort = devPort,
                        runtimeState = RuntimeLifecycleState.READY,
                        isHealthy = true,
                        lastLatencyMs = probe.latencyMs,
                        lastError = null,
                    ),
                    state = RuntimeLifecycleState.READY,
                    workspaceId = wsId,
                    workspaceDirPath = meta.rootPath,
                    targetWorkbenchUrl = targetUrl,
                    workbenchVerified = probe.verified,
                    apiPort = apiPort,
                    apiHealthy = apiHealthy,
                    devServerPort = devPort,
                    devServerHealthy = devHealthy,
                    gatewayPort = gatewayPort,
                    summaryMessage = "Built-in Web Workbench READY on http://127.0.0.1:${wb.port} (API :$apiPort, Dev :$devPort).",
                    diagnosticLogs = logs,
                )
            }

            WorkbenchKind.GITHUB_CODESPACES -> {
                val token = gitHubService.getStoredToken()
                if (token.isBlank()) {
                    logs += "4. GitHub token missing -> AUTHENTICATION_REQUIRED"
                    recordWorkbenchRegistry(wsId, profile, profile.url, RuntimeLifecycleState.AUTHENTICATION_REQUIRED, 401, "GitHub authentication required", logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.AUTHENTICATION_REQUIRED, lastError = "GitHub OAuth / PAT login required"),
                        state = RuntimeLifecycleState.AUTHENTICATION_REQUIRED,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = profile.url,
                        workbenchVerified = false,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = "GitHub authentication is required before launching Codespaces.",
                        remediationSteps = listOf(
                            "Tap the GitHub logo in the top-right corner to sign in with GitHub PAT or Device OAuth.",
                            "Once signed in, refresh and select an active Codespace.",
                        ),
                        diagnosticLogs = logs,
                    )
                }
                val userCheck = gitHubService.verifyAndFetchUser()
                if (userCheck.isFailure) {
                    val errMsg = userCheck.exceptionOrNull()?.message ?: "Invalid GitHub credentials"
                    logs += "4. GitHub user verify failed: $errMsg"
                    recordWorkbenchRegistry(wsId, profile, profile.url, RuntimeLifecycleState.AUTHENTICATION_REQUIRED, 401, errMsg, logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.AUTHENTICATION_REQUIRED, lastError = errMsg),
                        state = RuntimeLifecycleState.AUTHENTICATION_REQUIRED,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = profile.url,
                        workbenchVerified = false,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = "GitHub token expired or unauthorized: $errMsg",
                        remediationSteps = listOf("Re-authenticate GitHub in the top-right Account panel."),
                        diagnosticLogs = logs,
                    )
                }
                // Check real Codespaces list
                val csList = gitHubService.listCodespaces().getOrElse { emptyList() }
                val targetName = profile.id.removePrefix("cs_")
                val matched = csList.firstOrNull { it.name == targetName || it.webUrl == profile.url } ?: csList.firstOrNull()
                if (matched == null) {
                    logs += "4. Authenticated as @${userCheck.getOrNull()}, but no active Codespaces found."
                    recordWorkbenchRegistry(wsId, profile, profile.url, RuntimeLifecycleState.RUNTIME_MISSING, 404, "No Codespace found", logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.RUNTIME_MISSING, lastError = "No GitHub Codespace exists for this account."),
                        state = RuntimeLifecycleState.RUNTIME_MISSING,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = profile.url,
                        workbenchVerified = false,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = "Authenticated as @${userCheck.getOrNull()}, but no GitHub Codespace exists yet.",
                        remediationSteps = listOf("Create a Codespace in any GitHub repository on github.com/codespaces, then Sync here."),
                        diagnosticLogs = logs,
                    )
                }
                var finalCodespace: CodespaceRecord = matched
                if (finalCodespace.state != "Available") {
                    logs += "4. Codespace ${finalCodespace.displayName} state=${finalCodespace.state}; requesting start..."
                    gitHubService.startCodespace(finalCodespace.name)
                    val targetCodespaceName = finalCodespace.name
                    repeat(3) {
                        delay(1500)
                        val refreshed = gitHubService.listCodespaces().getOrNull()?.firstOrNull { it.name == targetCodespaceName }
                        if (refreshed != null) finalCodespace = refreshed
                        if (finalCodespace.state == "Available") return@repeat
                    }
                }
                if (finalCodespace.state != "Available") {
                    val stateOut = RuntimeLifecycleState.STARTING
                    recordWorkbenchRegistry(wsId, profile, finalCodespace.webUrl, stateOut, 202, "Codespace state=${finalCodespace.state}", logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(url = finalCodespace.webUrl, apiPort = apiPort, localhostPort = devPort, runtimeState = stateOut),
                        state = stateOut,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = finalCodespace.webUrl,
                        workbenchVerified = false,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = "Codespace '${finalCodespace.displayName}' is still ${finalCodespace.state}. Wait a moment and tap Retry.",
                        remediationSteps = listOf("Wait 10–20 seconds while GitHub boots the remote container, then tap Retry."),
                        diagnosticLogs = logs,
                    )
                }
                val finalUrl = WorkbenchVerifier.buildTargetWorkbenchUrl(finalCodespace.webUrl, profile.remoteFolderPath)
                logs += "4. Codespace Available: $finalUrl"
                recordWorkbenchRegistry(wsId, profile, finalUrl, RuntimeLifecycleState.READY, 200, null, logs)
                return@withContext WorkbenchLaunchVerification(
                    profile = profile.copy(url = finalUrl, apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.READY, isHealthy = true, lastError = null),
                    state = RuntimeLifecycleState.READY,
                    workspaceId = wsId,
                    workspaceDirPath = meta.rootPath,
                    targetWorkbenchUrl = finalUrl,
                    workbenchVerified = true,
                    apiPort = apiPort,
                    apiHealthy = apiHealthy,
                    devServerPort = devPort,
                    devServerHealthy = devHealthy,
                    gatewayPort = gatewayPort,
                    summaryMessage = "Codespace '${finalCodespace.displayName}' is READY.",
                    diagnosticLogs = logs,
                )
            }

            WorkbenchKind.TERMUX_CODE_SERVER -> {
                val wbUrl = WorkbenchVerifier.buildTargetWorkbenchUrl(
                    profile.url.ifBlank { "http://127.0.0.1:8080" },
                    profile.remoteFolderPath.ifBlank { meta.rootPath },
                )
                val probe = WorkbenchVerifier.verifyEndpoint(wbUrl, WorkbenchKind.TERMUX_CODE_SERVER)
                logs += "4. Termux code-server probe on $wbUrl -> ${probe.state.label}: ${probe.detail}"
                if (probe.verified) {
                    recordWorkbenchRegistry(wsId, profile, probe.resolvedUrl, RuntimeLifecycleState.READY, probe.httpCode, null, logs)
                    return@withContext WorkbenchLaunchVerification(
                        profile = profile.copy(url = probe.resolvedUrl, apiPort = apiPort, localhostPort = devPort, runtimeState = RuntimeLifecycleState.READY, isHealthy = true, lastLatencyMs = probe.latencyMs, lastError = null),
                        state = RuntimeLifecycleState.READY,
                        workspaceId = wsId,
                        workspaceDirPath = meta.rootPath,
                        targetWorkbenchUrl = probe.resolvedUrl,
                        workbenchVerified = true,
                        apiPort = apiPort,
                        apiHealthy = apiHealthy,
                        devServerPort = devPort,
                        devServerHealthy = devHealthy,
                        gatewayPort = gatewayPort,
                        summaryMessage = probe.detail,
                        diagnosticLogs = logs,
                    )
                }
                val termuxInstalled = isTermuxInstalled()
                val finalState = if (!termuxInstalled) RuntimeLifecycleState.RUNTIME_MISSING else probe.state
                val steps = if (!termuxInstalled) {
                    listOf(
                        "Termux is NOT installed on this device, so local `code-server` cannot run.",
                        "Primary Option: Set a Remote `code-server` / `OpenVSCode Server` URL (LAN / cloud / SSH tunnel) in Server Profile.",
                        "Termux Option: Install Termux (F-Droid) -> `pkg update && pkg install tur-repo && pkg install code-server` -> `code-server --bind-addr 127.0.0.1:8080 --auth none`.",
                    )
                } else {
                    listOf(
                        "Termux is installed, but `code-server` is not serving a verified VS Code Workbench on $wbUrl.",
                        "Run inside Termux: `code-server --bind-addr 127.0.0.1:8080 --auth none ${profile.remoteFolderPath.ifBlank { meta.rootPath }}`",
                        "Or use the Termux Launch button, allow external apps in `~/.termux/termux.properties` (`allow-external-apps=true`), then retry.",
                    )
                }
                recordWorkbenchRegistry(wsId, profile, wbUrl, finalState, probe.httpCode, probe.detail, logs)
                return@withContext WorkbenchLaunchVerification(
                    profile = profile.copy(apiPort = apiPort, localhostPort = devPort, runtimeState = finalState, isHealthy = false, lastError = probe.detail),
                    state = finalState,
                    workspaceId = wsId,
                    workspaceDirPath = meta.rootPath,
                    targetWorkbenchUrl = wbUrl,
                    workbenchVerified = false,
                    apiPort = apiPort,
                    apiHealthy = apiHealthy,
                    devServerPort = devPort,
                    devServerHealthy = devHealthy,
                    gatewayPort = gatewayPort,
                    summaryMessage = if (!termuxInstalled) "Termux code-server runtime is not installed. Use a Remote VS Code Server URL or install Termux code-server." else probe.detail,
                    remediationSteps = steps,
                    diagnosticLogs = logs,
                )
            }

            WorkbenchKind.REMOTE_CODE_SERVER, WorkbenchKind.VSCODE_TUNNEL_WEB -> {
                val targetUrl = WorkbenchVerifier.buildTargetWorkbenchUrl(profile.url, profile.remoteFolderPath)
                val probe = WorkbenchVerifier.verifyEndpoint(targetUrl, profile.workbenchKind)
                logs += "4. Remote Workbench probe on $targetUrl -> ${probe.state.label} (${probe.detectedSignature}): ${probe.detail}"
                recordWorkbenchRegistry(wsId, profile, probe.resolvedUrl, probe.state, probe.httpCode, if (probe.verified) null else probe.detail, logs)
                val steps = when (probe.state) {
                    RuntimeLifecycleState.READY -> emptyList()
                    RuntimeLifecycleState.AUTHENTICATION_REQUIRED -> listOf(
                        "Open the Workbench endpoint to complete remote password or tunnel sign-in.",
                    )
                    RuntimeLifecycleState.RUNTIME_MISSING -> listOf(
                        "Ensure a genuine VS Code-compatible server (`code-server`, `OpenVSCode Server`, or `code tunnel`) is running at $targetUrl.",
                        "Do NOT point the Workbench URL at the project dev server port (:$devPort); use your remote `code-server` URL.",
                    )
                    else -> listOf(
                        "Verify host reachability / HTTPS URL / tunnel online status for $targetUrl.",
                        "Alternatively, configure Termux `code-server` fallback on this Android device.",
                    )
                }
                return@withContext WorkbenchLaunchVerification(
                    profile = profile.copy(
                        url = probe.resolvedUrl.ifBlank { profile.url },
                        apiPort = apiPort,
                        localhostPort = devPort,
                        runtimeState = probe.state,
                        isHealthy = probe.verified,
                        lastLatencyMs = probe.latencyMs,
                        lastError = if (probe.verified) null else probe.detail,
                    ),
                    state = probe.state,
                    workspaceId = wsId,
                    workspaceDirPath = meta.rootPath,
                    targetWorkbenchUrl = probe.resolvedUrl.ifBlank { targetUrl },
                    workbenchVerified = probe.verified,
                    apiPort = apiPort,
                    apiHealthy = apiHealthy,
                    devServerPort = devPort,
                    devServerHealthy = devHealthy,
                    gatewayPort = gatewayPort,
                    summaryMessage = probe.detail,
                    remediationSteps = steps,
                    diagnosticLogs = logs,
                )
            }
        }
    }

    private fun recordWorkbenchRegistry(
        wsId: String,
        profile: ServerProfile,
        url: String,
        state: RuntimeLifecycleState,
        httpCode: Int,
        error: String?,
        logs: List<String>,
    ) {
        val port = runCatching { android.net.Uri.parse(url).port }.getOrDefault(-1).takeIf { it > 0 } ?: 0
        registry.upsert(
            RuntimeRegistryEntry(
                runtimeId = "rt_wb_$wsId",
                workspaceId = wsId,
                serverId = profile.id,
                workspaceSlug = profile.workspaceSlug,
                environmentScope = profile.environmentScope,
                role = RuntimePortRole.WORKBENCH,
                allocatedPort = port,
                endpointUrl = url,
                state = state,
                lastHealthCode = httpCode,
                lastError = error,
                recentLogs = logs.takeLast(20),
            ),
        )
    }

    fun getWorkspaceApiToken(workspaceId: String): String? = workspaceApis[workspaceId]?.sessionToken

    fun getGatewayPreviewUrl(workspaceId: String): String? {
        val gw = gatewayProxy ?: return null
        if (!gw.isRunning() || !workspaceDevPorts.containsKey(workspaceId)) return null
        val encodedToken = URLEncoder.encode(gw.sessionToken, "UTF-8")
        return "http://127.0.0.1:${gw.port}/preview/$workspaceId/index.html?token=$encodedToken"
    }

    fun getGatewaySessionToken(): String? = gatewayProxy?.sessionToken

    fun rotateGatewayToken(): String? = gatewayProxy?.rotateToken()

    suspend fun stopServer(port: Int) = withContext(Dispatchers.IO) {
        val removed = devServers.remove(port)
        removed?.stop()
        workspaceDevPorts.entries.removeAll { it.value == port }
        removed?.let {
            registry.updateState("ws_${storage.sanitizeSlug(it.workspaceSlug)}", RuntimePortRole.PROJECT_DEV_SERVER, RuntimeLifecycleState.UNREACHABLE, "Stopped by user")
        }
        refreshStatuses()
    }

    suspend fun restartServer(port: Int): Result<LocalServerStatus> {
        val existing = devServers[port] ?: return Result.failure(IllegalStateException("No managed dev server on port $port"))
        val slug = existing.workspaceSlug
        val proj = existing.projectId
        val scope = existing.environmentScope
        val wsId = workspaceDevPorts.entries.firstOrNull { it.value == port }?.key
            ?: "ws_${storage.sanitizeSlug(slug)}"
        stopServer(port)
        return startLocalWorkspaceServer(port, slug, proj, scope, wsId)
    }

    suspend fun probeEndpoint(url: String): Pair<Boolean, Long> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "http://$url"
            val req = Request.Builder().url(cleanUrl).get().build()
            httpClient.newCall(req).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                (resp.isSuccessful || resp.code in 200..399) to elapsed
            }
        } catch (_: Exception) {
            false to (System.currentTimeMillis() - start)
        }
    }

    suspend fun probeTcpPort(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        if (port !in 1..65535) return@withContext false
        try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 1500)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun probeHttpListening(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "http://$url"
            val req = Request.Builder().url(cleanUrl).get().build()
            httpClient.newCall(req).execute().use { resp ->
                resp.code in 100..599
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun executeCommand(
        command: String,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        workingDirOverride: java.io.File? = null,
    ): TerminalExecResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val trimmed = command.trim()
        val validation = CommandSafetyValidator.validate(trimmed)
        if (!validation.allowed) {
            return@withContext TerminalExecResult(126, "", validation.reason, System.currentTimeMillis() - t0)
        }

        when {
            trimmed == "ws-info" -> {
                val base = storage.baseDirFor(scope, workspaceSlugOrProjectId)
                val info = buildString {
                    appendLine("VS Ultra Android Runtime Diagnostics")
                    appendLine("Scope: ${scope.name} | Workspace: $workspaceSlugOrProjectId")
                    appendLine("Path: ${base.absolutePath}")
                    appendLine("Dev Servers: ${devServers.keys.sorted()} | Workspace APIs: ${workspaceApis.values.map { "${it.workspaceId}:${it.port}" }}")
                    appendLine("Gateway Proxy: ${gatewayProxy?.let { ":${it.port} running=${it.isRunning()}" } ?: "stopped"}")
                    appendLine("Termux Installed: ${isTermuxInstalled()}")
                    appendLine("Free Space: ${base.usableSpace / (1024 * 1024)} MB")
                }
                return@withContext TerminalExecResult(0, info, "", System.currentTimeMillis() - t0)
            }

            trimmed == "ws-ports" -> {
                val lines = buildString {
                    workbenchServers.values.forEach {
                        appendLine("[IDE] :${it.port} -> ${it.workspaceId} (${it.environmentScope.name}) running=${it.isRunning()}")
                    }
                    devServers.values.forEach {
                        appendLine("[DEV] :${it.port} -> ${it.workspaceSlug} (${it.environmentScope.name}) running=${it.isRunning()}")
                    }
                    workspaceApis.values.forEach {
                        appendLine("[API] :${it.port} -> ${it.workspaceId} running=${it.isRunning()}")
                    }
                    gatewayProxy?.let {
                        appendLine("[GW ] :${it.port} running=${it.isRunning()}")
                    }
                    if (isEmpty()) {
                        append("No active managed servers. TCP :8080 open=${probeTcpPort("127.0.0.1", 8080)}")
                    }
                }.trimEnd()
                return@withContext TerminalExecResult(0, lines, "", System.currentTimeMillis() - t0)
            }

            trimmed == "ws-files" -> {
                val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                val text = if (files.isEmpty()) "(empty workspace)" else files.joinToString("\n") {
                    val kind = if (it.isDirectory) "DIR " else "FILE"
                    "$kind ${it.relativePath} (${it.sizeBytes} B)"
                }
                return@withContext TerminalExecResult(0, text, "", System.currentTimeMillis() - t0)
            }
        }

        val baseWorkDir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
        val workDir = if (workingDirOverride != null && workingDirOverride.exists() && workingDirOverride.isDirectory) workingDirOverride else baseWorkDir
        processSemaphore.withPermit {
            var proc: Process? = null
            try {
                val pb = ProcessBuilder("/system/bin/sh", "-c", trimmed)
                    .directory(workDir)
                    .redirectErrorStream(false)
                val env = pb.environment()
                listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "GITHUB_TOKEN", "FIREBASE_TOKEN", "AWS_SECRET_ACCESS_KEY")
                    .forEach { env.remove(it) }
                env["HOME"] = workDir.absolutePath
                env["VS_WORKSPACE_SCOPE"] = scope.name
                val started = pb.start()
                proc = started
                runCatching { started.outputStream.close() }

                val (rawOut, rawErr, finished) = coroutineScope {
                    val outJob = async(Dispatchers.IO) { readBoundedStream(started.inputStream, 256 * 1024) }
                    val errJob = async(Dispatchers.IO) { readBoundedStream(started.errorStream, 256 * 1024) }
                    val done = started.waitFor(180, TimeUnit.SECONDS)
                    if (!done) {
                        terminateProcessTree(started)
                    }
                    Triple(outJob.await(), errJob.await(), done)
                }

                if (!finished) {
                    return@withContext TerminalExecResult(124, rawOut, "Command timed out after 180s.", System.currentTimeMillis() - t0)
                }
                val stdout = CommandSafetyValidator.redactSecrets(rawOut)
                val stderr = CommandSafetyValidator.redactSecrets(rawErr)
                if (started.exitValue() != 0 && stderr.isNotBlank()) {
                    recordRuntimeError("Terminal:${trimmed.take(30)}", stderr)
                }
                TerminalExecResult(started.exitValue(), stdout, stderr, System.currentTimeMillis() - t0)
            } catch (ce: CancellationException) {
                proc?.let { terminateProcessTree(it) }
                throw ce
            } catch (e: Exception) {
                proc?.let { terminateProcessTree(it) }
                TerminalExecResult(1, "", "Shell execution failed: ${e.message}", System.currentTimeMillis() - t0)
            }
        }
    }


    private fun terminateProcessTree(proc: Process) {
        runCatching {
            val method = Process::class.java.getMethod("descendants")
            val stream = method.invoke(proc) as? java.util.stream.Stream<*>
            stream?.forEach { child ->
                runCatching {
                    child?.javaClass?.getMethod("destroyForcibly")?.invoke(child)
                }
            }
        }
        runCatching { proc.destroyForcibly() }
    }

    private fun readBoundedStream(stream: InputStream, maxBytes: Int): String {
        val buf = ByteArray(4096)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        var truncated = false
        stream.use { s ->
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                val allowed = (maxBytes - total).coerceAtLeast(0)
                if (allowed > 0) {
                    val toWrite = minOf(n, allowed)
                    out.write(buf, 0, toWrite)
                    total += toWrite
                }
                if (total >= maxBytes && n > allowed) {
                    truncated = true
                }
            }
        }
        val text = out.toString(Charsets.UTF_8.name())
        return if (truncated) "$text\n... [output truncated at ${maxBytes / 1024}KB]" else text
    }

    @Suppress("DEPRECATION")
    fun isTermuxInstalled(): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo("com.termux", PackageManager.PackageInfoFlags.of(0))
            } else {
                context.packageManager.getPackageInfo("com.termux", 0)
            }
            true
        } catch (_: Exception) {
            false
        }

    fun buildTermuxCodeServerLaunchIntent(port: Int = 8080, folderPath: String = ""): Intent =
        Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/code-server")
            val args = buildList {
                add("--bind-addr")
                add("127.0.0.1:$port")
                add("--auth")
                add("none")
                if (folderPath.isNotBlank()) add(folderPath)
            }.toTypedArray()
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }

    /**
     * Scans and allocates a free local port (avoiding reserved ports such as 8085 and active sockets).
     */
    fun scanFreeLocalPort(
        preferredPort: Int = 8080,
        rangeStart: Int = 8080,
        rangeEnd: Int = 8999,
    ): Int {
        if (preferredPort in 1024..65535 && preferredPort !in reservedPorts && !codeServerProcesses.containsKey(preferredPort) && isPortAvailable(preferredPort)) {
            return preferredPort
        }
        for (port in rangeStart..rangeEnd) {
            if (port !in reservedPorts && !codeServerProcesses.containsKey(port) && isPortAvailable(port)) {
                return port
            }
        }
        return allocatePort(preferredPort, EnvironmentScope.USER_FACING, RuntimePortRole.WORKBENCH)
    }

    /**
     * Formats QEMU Slirp user-net hostfwd flag so StartVM guest services can forward cleanly
     * into the dynamically allocated 127.0.0.1 host port without touching guest RAM/CPU clamping.
     */
    fun buildQemuHostFwdSpec(hostPort: Int, guestPort: Int = 8080): String =
        "hostfwd=tcp:127.0.0.1:$hostPort-:$guestPort"

    fun buildCodeServerCommand(port: Int, workspaceDir: String): String =
        "code-server --auth none --bind-addr 127.0.0.1:$port $workspaceDir"

    private data class ResolvedWorkbenchBinary(
        val path: String,
        val baseArgs: List<String>,
        val isElectronCli: Boolean,
        val isOpenVsCode: Boolean,
    )

    private fun tryEnsureExecutable(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (!file.canExecute()) {
            runCatching { file.setExecutable(true, false) }
        }
        return file.canExecute()
    }

    private fun resolveExecutableCodeServerBinary(): ResolvedWorkbenchBinary? {
        val candidateFiles = buildList {
            add(File("/data/data/com.termux/files/usr/bin/code-server"))
            add(File(context.filesDir, "runtime/bin/code-server"))
            add(File(context.filesDir, "runtime/bin/openvscode-server"))
            System.getenv("PATH")?.split(':').orEmpty().filter { it.isNotBlank() }.forEach { dir ->
                add(File(dir, "code-server"))
                add(File(dir, "openvscode-server"))
                add(File(dir, "code"))
            }
        }
        for (bin in candidateFiles) {
            if (!tryEnsureExecutable(bin)) continue
            return when (bin.name) {
                "code" -> ResolvedWorkbenchBinary(
                    path = bin.absolutePath,
                    baseArgs = listOf("serve-web", "--without-connection-token", "--host", "127.0.0.1", "--disable-gpu", "--no-sandbox"),
                    isElectronCli = true,
                    isOpenVsCode = false,
                )
                "openvscode-server" -> ResolvedWorkbenchBinary(
                    path = bin.absolutePath,
                    baseArgs = listOf("--without-connection-token", "--host", "127.0.0.1"),
                    isElectronCli = false,
                    isOpenVsCode = true,
                )
                else -> ResolvedWorkbenchBinary(
                    path = bin.absolutePath,
                    baseArgs = listOf("--auth", "none", "--disable-telemetry", "--bind-addr"),
                    isElectronCli = false,
                    isOpenVsCode = false,
                )
            }
        }
        return null
    }

    /**
     * Orchestrates an AI Localhost or Built-in Terminal code-server workspace:
     * 1) Scans/binds a free local port (avoiding collisions)
     * 2) Ensures workspace files & Workspace API exist
     * 3) Starts native/local `code-server` if executable on device, drains stdout/stderr & checks exitCode,
     *    and polls for real TCP + HTTP readiness before returning
     * 4) Promotes LocalWorkspaceService with optional CPU WakeLock and emits QEMU hostfwd spec + fallback URL
     */
    suspend fun startLocalCodeServerWorkspace(
        scope: EnvironmentScope,
        workspaceSlug: String,
        preferredPort: Int = 8080,
        wakeLockEnabled: Boolean = false,
        mode: WorkspaceHubMode = WorkspaceHubMode.AI_LOCALHOST,
        guestVmPort: Int = 8080,
    ): LocalCodeServerSession = withContext(Dispatchers.IO) {
        val meta = storage.ensureWorkspaceRegistered(scope, workspaceSlug)
        val workspaceDir = storage.baseDirFor(scope, workspaceSlug)
        val files = storage.listWorkspaceFiles(scope, workspaceSlug)
        if (files.isEmpty()) {
            val starter = File(workspaceDir, "index.html")
            if (!starter.exists()) {
                starter.writeText(
                    """
                    <!doctype html>
                    <html>
                    <head><meta charset="utf-8"><title>${workspaceSlug} Workspace</title></head>
                    <body style="font-family:monospace;background:#0d1117;color:#e6edf3;padding:24px;">
                    <h2>VS Ultra Localhost Workspace ($workspaceSlug)</h2>
                    <p>Workspace directory: ${workspaceDir.absolutePath}</p>
                    </body>
                    </html>
                    """.trimIndent(),
                )
            }
        }

        val existingBinaryPort = codeServerProcesses.entries.firstOrNull { it.value.isAlive }?.key
        val port = existingBinaryPort ?: scanFreeLocalPort(preferredPort = preferredPort)
        val launchCmd = buildCodeServerCommand(port, workspaceDir.absolutePath)
        val hostFwd = buildQemuHostFwdSpec(port, guestVmPort)
        val baseProbeUrl = "http://127.0.0.1:$port"

        ensureWorkspaceApi(meta.workspaceId, workspaceSlug, scope)
        ensureGatewayProxy()
        val devFallbackPort = if (port == 8850) 8851 else 8850
        val devFallback = startLocalWorkspaceServer(
            preferredPort = devFallbackPort,
            workspaceSlug = workspaceSlug,
            projectId = meta.projectId,
            scope = scope,
            workspaceId = meta.workspaceId,
        ).getOrNull()
        val fallbackPreviewUrl = getGatewayPreviewUrl(meta.workspaceId) ?: devFallback?.url

        var binaryListening = existingBinaryPort != null && probeTcpPort("127.0.0.1", existingBinaryPort)
        var httpReady = binaryListening && probeHttpListening(baseProbeUrl)
        var processExitCode: Int? = null
        val diagnosticsLog = StringBuilder()

        if (!httpReady) {
            val resolved = resolveExecutableCodeServerBinary()
            if (resolved != null) {
                val cmdArgs = when {
                    resolved.isElectronCli || resolved.isOpenVsCode ->
                        listOf(resolved.path) + resolved.baseArgs + listOf("--port", port.toString(), workspaceDir.absolutePath)
                    else ->
                        listOf(resolved.path) + resolved.baseArgs + listOf("127.0.0.1:$port", workspaceDir.absolutePath)
                }
                val procRun = runCatching {
                    val pb = ProcessBuilder(cmdArgs)
                        .directory(workspaceDir)
                        .redirectErrorStream(false)
                    val env = pb.environment()
                    listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "GITHUB_TOKEN", "FIREBASE_TOKEN", "AWS_SECRET_ACCESS_KEY")
                        .forEach { env.remove(it) }
                    env["HOME"] = workspaceDir.absolutePath
                    env["XDG_CONFIG_HOME"] = File(workspaceDir, ".config").apply { mkdirs() }.absolutePath
                    env["XDG_DATA_HOME"] = File(workspaceDir, ".local/share").apply { mkdirs() }.absolutePath
                    env["NODE_OPTIONS"] = "--max-old-space-size=512"

                    val proc = pb.start()
                    codeServerProcesses[port] = proc
                    runCatching { proc.outputStream.close() }

                    val outCapture = StringBuilder()
                    val errCapture = StringBuilder()
                    val drainOut = runtimeScope.async {
                        val s = readBoundedStream(proc.inputStream, 16 * 1024)
                        synchronized(outCapture) { outCapture.append(s) }
                    }
                    val drainErr = runtimeScope.async {
                        val s = readBoundedStream(proc.errorStream, 16 * 1024)
                        synchronized(errCapture) { errCapture.append(s) }
                    }

                    // Readiness poll: require TCP accept + HTTP response, fail fast if process dies
                    repeat(25) {
                        if (!proc.isAlive) {
                            processExitCode = proc.exitValue()
                            return@repeat
                        }
                        if (probeTcpPort("127.0.0.1", port)) {
                            binaryListening = true
                            if (probeHttpListening(baseProbeUrl)) {
                                httpReady = true
                                return@repeat
                            }
                        }
                        delay(200)
                    }

                    if (!proc.isAlive) {
                        drainOut.await()
                        drainErr.await()
                        codeServerProcesses.remove(port)
                        val errText = CommandSafetyValidator.redactSecrets(errCapture.toString().trim())
                        val outText = CommandSafetyValidator.redactSecrets(outCapture.toString().trim())
                        val code = processExitCode ?: runCatching { proc.exitValue() }.getOrDefault(-1)
                        processExitCode = code
                        val detail = "Binary '${File(resolved.path).name}' exited with code $code: " +
                            errText.ifBlank { outText }.ifBlank { "no stderr output" }
                        diagnosticsLog.append(detail)
                        recordRuntimeError("code-server", detail)
                    } else if (!httpReady) {
                        val errText = synchronized(errCapture) { CommandSafetyValidator.redactSecrets(errCapture.toString().trim()) }
                        diagnosticsLog.append(
                            if (binaryListening) {
                                "TCP :$port opened but HTTP workbench did not respond within 5s. ${errText.take(200)}"
                            } else {
                                "Process running but port :$port not listening yet. ${errText.take(200)}"
                            },
                        )
                    }
                }
                procRun.onFailure { err ->
                    val msg = "Failed to spawn '${resolved.path}': ${err.message ?: err::class.simpleName}"
                    diagnosticsLog.append(msg)
                    recordRuntimeError("code-server", msg)
                }
            } else {
                // Check if user already started code-server externally in Termux or via QEMU hostfwd
                repeat(3) { attempt ->
                    if (probeTcpPort("127.0.0.1", port)) {
                        binaryListening = true
                        if (probeHttpListening(baseProbeUrl)) {
                            httpReady = true
                            return@repeat
                        }
                    }
                    if (attempt < 2) delay(150)
                }
                if (!httpReady) {
                    val termuxStatus = if (isTermuxInstalled()) {
                        "Termux is installed, but nothing is serving on 127.0.0.1:$port yet. Run: $launchCmd"
                    } else {
                        "No local code-server binary accessible inside app sandbox. Start code-server in Termux (`$launchCmd`) or connect a QEMU hostfwd VM (`$hostFwd`), or switch to GitHub Codespaces."
                    }
                    diagnosticsLog.append(termuxStatus)
                }
            }
        }

        val url = WorkbenchVerifier.buildTargetWorkbenchUrl(
            baseProbeUrl,
            workspaceDir.absolutePath,
        )
        LocalWorkspaceService.start(
            context = context,
            port = port,
            modeLabel = mode.label,
            wakeLockEnabled = wakeLockEnabled,
        )
        val diagSummary = diagnosticsLog.toString().trim()
        val finalState = when {
            httpReady -> RuntimeLifecycleState.READY
            processExitCode != null -> RuntimeLifecycleState.CRASHED
            !binaryListening && !isTermuxInstalled() -> RuntimeLifecycleState.RUNTIME_MISSING
            binaryListening -> RuntimeLifecycleState.STARTING
            else -> RuntimeLifecycleState.UNREACHABLE
        }
        registry.upsert(
            RuntimeRegistryEntry(
                runtimeId = "rt_codeserver_${meta.workspaceId}",
                workspaceId = meta.workspaceId,
                serverId = "codeserver_$workspaceSlug",
                workspaceSlug = workspaceSlug,
                environmentScope = scope,
                role = RuntimePortRole.WORKBENCH,
                allocatedPort = port,
                endpointUrl = url,
                state = finalState,
                lastHealthCode = if (httpReady) 200 else 0,
                lastError = diagSummary.ifBlank { null },
                recentLogs = listOfNotNull(
                    "Command: $launchCmd",
                    "QEMU: $hostFwd",
                    "TCP: $binaryListening | HTTP: $httpReady",
                    processExitCode?.let { "ExitCode: $it" },
                    diagSummary.takeIf { it.isNotBlank() }?.let { "Diag: ${it.take(220)}" },
                ),
            ),
        )
        LocalCodeServerSession(
            port = port,
            workspaceSlug = workspaceSlug,
            workspaceDir = workspaceDir.absolutePath,
            workbenchUrl = url,
            launchCommand = launchCmd,
            isCodeServerBinaryRunning = binaryListening && httpReady,
            hostFwdSpec = hostFwd,
            mode = mode,
            httpReady = httpReady,
            exitCode = processExitCode,
            startupDiagnostics = diagSummary,
            fallbackPreviewUrl = fallbackPreviewUrl,
        )
    }

    fun getServerLogs(port: Int): List<String> = devServers[port]?.logs?.toList().orEmpty()

    fun toggleForegroundKeepAlive(enabled: Boolean) {
        if (enabled) {
            val ports = devServers.keys.sorted().joinToString(", ") { ":$it" }.ifBlank { "standby" }
            RuntimeForegroundService.start(context, "Active local ports: $ports")
        } else {
            RuntimeForegroundService.stop(context)
        }
    }

    private fun buildDevStatus(s: EmbeddedHttpServer, healthy: Boolean = s.isRunning()): LocalServerStatus =
        LocalServerStatus(
            port = s.port,
            workspaceSlug = s.workspaceSlug,
            projectId = s.projectId,
            environmentScope = s.environmentScope,
            isRunning = s.isRunning(),
            role = RuntimePortRole.PROJECT_DEV_SERVER,
            healthStatus = if (healthy) "HEALTHY" else "STOPPED",
            lifecycleState = if (healthy) RuntimeLifecycleState.RUNNING else RuntimeLifecycleState.UNREACHABLE,
            url = "http://127.0.0.1:${s.port}",
            startedAt = s.startedAt.get(),
            requestCount = s.requestCount.get(),
            logs = s.logs.toList(),
        )

    private fun refreshStatuses() {
        val merged = mutableMapOf<Int, LocalServerStatus>()
        devServers.forEach { (port, srv) -> merged[port] = buildDevStatus(srv) }
        workbenchServers.values.forEach { wb ->
            merged[wb.port] = LocalServerStatus(
                port = wb.port,
                workspaceSlug = wb.workspaceSlug,
                projectId = wb.workspaceId,
                environmentScope = wb.environmentScope,
                isRunning = wb.isRunning(),
                role = RuntimePortRole.WORKBENCH,
                healthStatus = if (wb.isRunning()) "WORKBENCH_READY" else "STOPPED",
                lifecycleState = if (wb.isRunning()) RuntimeLifecycleState.READY else RuntimeLifecycleState.UNREACHABLE,
                url = "http://127.0.0.1:${wb.port}",
                startedAt = wb.startedAt.get(),
                requestCount = wb.requestCount.get(),
                logs = wb.logs.toList(),
            )
        }
        workspaceApis.values.forEach { api ->
            merged[api.port] = LocalServerStatus(
                port = api.port,
                workspaceSlug = api.workspaceSlug,
                projectId = api.workspaceId,
                environmentScope = api.environmentScope,
                isRunning = api.isRunning(),
                role = RuntimePortRole.WORKSPACE_API,
                healthStatus = if (api.isRunning()) "API_HEALTHY" else "STOPPED",
                lifecycleState = if (api.isRunning()) RuntimeLifecycleState.RUNNING else RuntimeLifecycleState.UNREACHABLE,
                url = "http://127.0.0.1:${api.port}",
                startedAt = api.startedAt.get(),
                requestCount = api.requestCount.get(),
                logs = api.logs.toList(),
            )
        }
        _serverStatuses.value = merged
    }

    fun shutdownAll() {
        codeServerProcesses.values.forEach { terminateProcessTree(it) }
        codeServerProcesses.clear()
        workbenchServers.values.forEach { it.stop() }
        workbenchServers.clear()
        devServers.values.forEach { it.stop() }
        devServers.clear()
        workspaceApis.values.forEach { it.stop() }
        workspaceApis.clear()
        workspaceDevPorts.clear()
        gatewayProxy?.stop()
        gatewayProxy = null
        refreshStatuses()
    }
}
