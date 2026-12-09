package com.vsultra.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.ai.KnowledgeDocs
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.ModelCapabilityRegistry
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.firebase.FirestoreSyncRepository
import com.vsultra.app.core.firebase.checkFirebaseAvailability
import com.vsultra.app.core.runtime.LocalGatewayProxy
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.FirebaseAvailabilityState
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.vsultra.app.core.backup.SeparatedBackupManager
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.runtime.PersistedRuntimeRegistry
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.runtime.WorkbenchVerifier
import com.vsultra.app.core.security.OwnerSecurityManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.core.webview.WebViewOriginPolicy
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LocalhostRuntimeKind
import com.vsultra.app.domain.OwnerRoleState
import com.vsultra.app.domain.RestoreConflictPolicy
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.RuntimePortRole
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.SpringPhase
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkbenchLaunchVerification
import com.vsultra.app.ui.components.AccountLoginHubDialog
import com.vsultra.app.ui.components.RuntimeDiagnosticsDialog
import com.vsultra.app.ui.components.TopRightAccountCornerActions
import com.vsultra.app.ui.screens.evaluateRenderProcessGone
import com.vsultra.app.ui.theme.VsUltraTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VsUltraCoreTests {
    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var storage: InternalStorageManager
    private lateinit var runtimeManager: RuntimeManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "workspaces").deleteRecursively()
        File(context.filesDir, "internal").deleteRecursively()
        File(context.filesDir, "backups").deleteRecursively()
        storage = InternalStorageManager(context)
        runtimeManager = RuntimeManager(context, storage)
    }

    @After
    fun tearDown() {
        runtimeManager.shutdownAll()
    }

    @Test
    fun `test A - storage separates user workspaces from internal AI environment and blocks traversal`() {
        val userDir = storage.getUserWorkspaceDir("user-demo")
        val internalRoot = storage.getInternalProjectRoot("ai-proj-1")
        assertTrue(userDir.exists())
        assertTrue(File(internalRoot, "source").isDirectory)
        assertTrue(File(internalRoot, "config").isDirectory)
        assertTrue(File(internalRoot, "metadata").isDirectory)
        assertTrue(File(internalRoot, "recovery").isDirectory)
        assertFalse(internalRoot.canonicalPath.startsWith(userDir.canonicalPath))

        var traversalBlocked = false
        try {
            storage.resolveSafeFile(userDir, "../../secret.txt")
        } catch (_: SecurityException) {
            traversalBlocked = true
        }
        assertTrue("Path traversal must be blocked", traversalBlocked)
    }

    @Test
    fun `test A2 - bidirectional workspace sync mirrors newer files without breaking SHA-256 check`() {
        storage.writeFile(EnvironmentScope.USER_FACING, "sync-slug", "app.kt", "fun main() = println(1)")
        storage.writeFile(EnvironmentScope.INTERNAL_AI, "sync-proj", "helper.kt", "fun help() = Unit")
        val internalHelper = storage.resolveSafeFile(storage.getInternalProjectSourceDir("sync-proj"), "helper.kt")
        internalHelper.setLastModified(System.currentTimeMillis() + 5_000L)

        val synced = storage.syncLinkedProjectBidirectional("sync-proj", "sync-slug")
        assertTrue(synced >= 2)
        assertEquals(
            "fun main() = println(1)",
            storage.readFile(EnvironmentScope.INTERNAL_AI, "sync-proj", "app.kt"),
        )
        assertEquals(
            "fun help() = Unit",
            storage.readFile(EnvironmentScope.USER_FACING, "sync-slug", "helper.kt"),
        )
    }

    @Test
    fun `test B - spring recovery engine persists checkpoints prevents duplicate idempotent steps and recovers`() = runBlocking {
        val engine1 = SpringRecoveryEngine(storage)
        engine1.startOrUpdateTask(
            taskId = "task_spring_1",
            projectId = "ai-proj-1",
            workspaceId = "ai-proj-1",
            scope = EnvironmentScope.INTERNAL_AI,
            summary = "Scaffold feature",
            step = "writing_source",
            phase = SpringPhase.EXECUTING,
            pendingOps = listOf("step_write", "step_verify"),
            lastCommand = "ws-info",
        )
        storage.writeFile(EnvironmentScope.INTERNAL_AI, "ai-proj-1", "main.kt", "fun main() {}")
        engine1.recordModifiedFile("task_spring_1", "main.kt")

        var executionCount = 0
        val firstRun = engine1.runIdempotentStep("task_spring_1", "key_create_main", "step_write") {
            executionCount++
            "created"
        }
        assertEquals("created", firstRun)
        assertEquals(1, executionCount)

        val engine2 = SpringRecoveryEngine(storage)
        val interrupted = engine2.loadLatestInterruptedCheckpoint()
        assertNotNull(interrupted)
        assertEquals(SpringPhase.INTERRUPTED, interrupted!!.phase)
        assertTrue("key_create_main" in interrupted.completedIdempotencyKeys)

        val recovered = engine2.performAutonomousRecovery(interrupted)
        assertEquals(SpringPhase.RECOVERING, recovered.phase)
        assertTrue("main.kt" in recovered.modifiedFiles)

        val repeatedRun = engine2.runIdempotentStep("task_spring_1", "key_create_main", "step_write") {
            executionCount++
            "should_not_run"
        }
        assertNull(repeatedRun)
        assertEquals("Idempotency key must block duplicate execution", 1, executionCount)
    }

    @Test
    fun `test C - loopback http server avoids reserved 8085 and answers real health endpoint with role tag`() = runBlocking {
        val allocated = runtimeManager.allocatePort(8085, EnvironmentScope.USER_FACING)
        assertNotEquals(8085, allocated)

        storage.writeFile(EnvironmentScope.USER_FACING, "live-web", "index.html", "<h1>Live Workspace</h1>")
        val result = runtimeManager.startLocalWorkspaceServer(
            preferredPort = 8091,
            workspaceSlug = "live-web",
            projectId = "proj-live",
            scope = EnvironmentScope.USER_FACING,
        )
        assertTrue(result.isSuccess)
        val status = result.getOrThrow()
        assertTrue(status.isRunning)
        assertTrue(status.port in 1024..65535)
        assertNotEquals(8085, status.port)

        val client = OkHttpClient()
        client.newCall(Request.Builder().url("http://127.0.0.1:${status.port}/health").build()).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"status\":\"ok\""))
            assertTrue(body.contains("PROJECT_DEV_SERVER"))
            assertTrue(body.contains("\"isVsCodeWorkbench\":false"))
            assertTrue(body.contains("live-web"))
        }

        val probe = runtimeManager.probeEndpoint("http://127.0.0.1:${status.port}/index.html")
        assertTrue(probe.first)

        runtimeManager.stopServer(status.port)
        assertFalse(runtimeManager.probeTcpPort("127.0.0.1", status.port))
    }

    @Test
    fun `test D - command safety blocks destructive commands redacts secrets and executes ws commands`() = runBlocking {
        assertFalse(CommandSafetyValidator.validate("rm -rf /").allowed)
        assertFalse(CommandSafetyValidator.validate("mkfs.ext4 /dev/sda1").allowed)
        assertTrue(CommandSafetyValidator.validate("rm temp.txt").requiresConfirmation)

        val redacted = CommandSafetyValidator.redactSecrets("token=ghp_1234567890abcdefghijklmnop AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz12345")
        assertFalse(redacted.contains("ghp_1234567890"))
        assertFalse(redacted.contains("AIzaSy"))
        assertTrue(redacted.contains("[REDACTED_TOKEN]"))

        val infoExec = runtimeManager.executeCommand("ws-info", EnvironmentScope.USER_FACING, "ai-workspace")
        assertEquals(0, infoExec.exitCode)
        assertTrue(infoExec.stdout.contains("VS Ultra Android Runtime Diagnostics"))
    }

    @Test
    fun `test E - owner security rejects unauthenticated user from enrolling or encrypting internal data`() {
        val security = OwnerSecurityManager(context, storage)
        assertFalse(security.state.value.isVerifiedOwner)

        val enrollAttempt = security.enrollSecurityCode("SuperSecret123!".toCharArray())
        assertTrue(enrollAttempt.isFailure)

        val backupManager = SeparatedBackupManager(storage, security)
        val internalBackupAttempt = backupManager.createOwnerInternalEncryptedBackup("SuperSecret123!".toCharArray())
        assertTrue(internalBackupAttempt.isFailure)
    }

    @Test
    fun `test F - ordinary backup excludes internal secrets node_modules logs and applies conflict policy`() {
        val security = OwnerSecurityManager(context, storage)
        val backupManager = SeparatedBackupManager(storage, security)

        storage.writeFile(EnvironmentScope.USER_FACING, "bk-ws", "main.kt", "val v = 1")
        storage.writeFile(EnvironmentScope.USER_FACING, "bk-ws", ".env", "API_KEY=secret_value")
        storage.writeFile(EnvironmentScope.USER_FACING, "bk-ws", "node_modules/pkg/index.js", "module.exports={}")
        storage.writeFile(EnvironmentScope.USER_FACING, "bk-ws", "debug.log", "noisy log")
        storage.writeFile(EnvironmentScope.INTERNAL_AI, "ai_secret_proj", "secret.txt", "internal ai state")

        val summary = backupManager.createOrdinaryBackup().getOrThrow()
        assertFalse(summary.isOwnerEncryptedInternal)
        assertTrue(summary.includedFilesCount >= 1)
        assertTrue(summary.excludedItemsCount >= 4)

        storage.writeFile(EnvironmentScope.USER_FACING, "bk-ws", "main.kt", "val v = 2")
        val pkgFile = File(summary.filePath)

        backupManager.restoreBackup(pkgFile, RestoreConflictPolicy.KEEP_EXISTING).getOrThrow()
        assertEquals("val v = 2", storage.readFile(EnvironmentScope.USER_FACING, "bk-ws", "main.kt"))

        backupManager.restoreBackup(pkgFile, RestoreConflictPolicy.RESTORE_AS_COPY).getOrThrow()
        val filesAfterCopy = storage.listWorkspaceFiles(EnvironmentScope.USER_FACING, "bk-ws")
        assertTrue(filesAfterCopy.any { it.name.startsWith("main_restored_") })

        backupManager.restoreBackup(pkgFile, RestoreConflictPolicy.OVERWRITE).getOrThrow()
        assertEquals("val v = 1", storage.readFile(EnvironmentScope.USER_FACING, "bk-ws", "main.kt"))
    }

    @Test
    fun `test G - webview origin allowlist and capability registry match specification`() {
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("http://127.0.0.1:8080"))
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("http://localhost:8081"))
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("https://demo.github.dev/workspace"))
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("https://vscode.dev/github/org/repo"))
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("https://abc.tunnels.api.visualstudio.com"))
        assertTrue(WebViewOriginPolicy.isTrustedOrigin("http://192.168.1.50:8080", allowedCustomHost = "192.168.1.50"))
        assertFalse(WebViewOriginPolicy.isTrustedOrigin("https://evil-phishing.example.com"))
        assertFalse(WebViewOriginPolicy.isTrustedOrigin("javascript:alert(1)"))

        val models = ModelCapabilityRegistry.models
        assertTrue(models.any { it.id == "gemini-2.5-flash" && it.supportsToolCalling })
        assertTrue(models.any { it.id == "offline-assistant" && it.isOfflineCapable })
        assertTrue(KnowledgeDocs.getServerTemplates().size >= 3)
        assertTrue(KnowledgeDocs.commandCatalog.isNotEmpty())
    }

    @Test
    fun `test H - compact top-right corner logo buttons open account login hub with Google and GitHub buttons`() {
        composeTestRule.setContent {
            VsUltraTheme {
                var showHub by remember { mutableStateOf(false) }
                TopRightAccountCornerActions(
                    ownerState = OwnerRoleState(isSignedIn = false),
                    gitHubUsername = "",
                    onOpenAccountHub = { showHub = true },
                )
                if (showHub) {
                    AccountLoginHubDialog(
                        ownerState = OwnerRoleState(isSignedIn = false),
                        gitHubUsername = "",
                        deviceCodePrompt = null,
                        onDismiss = { showHub = false },
                        onGoogleAuthChanged = {},
                        onConnectGitHubPat = {},
                        onDisconnectGitHub = {},
                        onAuthNotification = { _, _, _ -> },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("corner_google_login_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("corner_github_login_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("corner_google_login_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("account_hub_github_connect_button").assertIsDisplayed()
    }

    @Test
    fun `test I - separated dynamic ports avoid collisions and PersistedRuntimeRegistry reconciles on cold start`() = runBlocking {
        val meta = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, "multi-ws")
        val api = runtimeManager.ensureWorkspaceApi(meta.workspaceId, "multi-ws", EnvironmentScope.USER_FACING).getOrThrow()
        val dev = runtimeManager.startLocalWorkspaceServer(0, "multi-ws", meta.projectId, EnvironmentScope.USER_FACING, meta.workspaceId).getOrThrow()
        val gwPort = runtimeManager.ensureGatewayProxy()

        assertTrue(api.port in 1024..65535)
        assertTrue(dev.port in 1024..65535)
        assertTrue(gwPort in 1024..65535)
        assertEquals(3, setOf(api.port, dev.port, gwPort).size)

        // Ensure second workspace gets distinct ports without collision
        val meta2 = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, "second-ws")
        val api2 = runtimeManager.ensureWorkspaceApi(meta2.workspaceId, "second-ws", EnvironmentScope.USER_FACING).getOrThrow()
        val dev2 = runtimeManager.startLocalWorkspaceServer(0, "second-ws", meta2.projectId, EnvironmentScope.USER_FACING, meta2.workspaceId).getOrThrow()
        assertNotEquals(api.port, api2.port)
        assertNotEquals(dev.port, dev2.port)

        // Simulate cold restart with fresh PersistedRuntimeRegistry reading disk file
        val reloadedRegistry = PersistedRuntimeRegistry(storage)
        val persistedApi = reloadedRegistry.findByWorkspaceAndRole(meta.workspaceId, RuntimePortRole.WORKSPACE_API)
        assertNotNull(persistedApi)
        assertEquals(api.port, persistedApi!!.allocatedPort)
        assertEquals(
            "Cold start must downgrade stale RUNNING state to UNREACHABLE until re-probed",
            RuntimeLifecycleState.UNREACHABLE,
            persistedApi.state,
        )
    }

    @Test
    fun `test J - WorkspaceApiServer enforces auth performs file CRUD rename search and Gateway isolates preview`() = runBlocking {
        val meta = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, "api-ws")
        val api = runtimeManager.ensureWorkspaceApi(meta.workspaceId, "api-ws", EnvironmentScope.USER_FACING).getOrThrow()
        val dev = runtimeManager.startLocalWorkspaceServer(0, "api-ws", meta.projectId, EnvironmentScope.USER_FACING, meta.workspaceId).getOrThrow()
        val gwPort = runtimeManager.ensureGatewayProxy()

        storage.writeFile(EnvironmentScope.USER_FACING, "api-ws", "index.html", "<h1>Dev Server Output</h1>")

        val client = OkHttpClient()
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val baseApi = "http://127.0.0.1:${api.port}"

        // 1. Unauthenticated API call rejected with 401
        client.newCall(Request.Builder().url("$baseApi/api/files").build()).execute().use { resp ->
            assertEquals(401, resp.code)
        }

        // 2. Create file with Bearer token
        val createReq = Request.Builder()
            .url("$baseApi/api/file")
            .header("Authorization", "Bearer ${api.sessionToken}")
            .post(JSONObject().put("path", "src/main.ts").put("content", "export const needleToken = 42;").toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(createReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // 3. Rename file via API
        val renameReq = Request.Builder()
            .url("$baseApi/api/rename")
            .header("Authorization", "Bearer ${api.sessionToken}")
            .post(JSONObject().put("from", "src/main.ts").put("to", "src/renamed.ts").toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(renameReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // 4. Search content via API
        val searchReq = Request.Builder()
            .url("$baseApi/api/search?q=needleToken")
            .header("Authorization", "Bearer ${api.sessionToken}")
            .build()
        client.newCall(searchReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val json = JSONObject(resp.body?.string().orEmpty())
            val matches = json.getJSONArray("matches")
            assertTrue(matches.length() >= 1)
            val first = matches.getJSONObject(0)
            assertEquals("src/renamed.ts", first.getString("relativePath"))
            assertTrue(first.getString("snippet").contains("needleToken"))
        }

        // 5. Execute terminal command via API
        val termReq = Request.Builder()
            .url("$baseApi/api/terminal")
            .header("Authorization", "Bearer ${api.sessionToken}")
            .post(JSONObject().put("command", "ws-files").toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(termReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val json = JSONObject(resp.body?.string().orEmpty())
            assertTrue(json.getString("stdout").contains("src/renamed.ts"))
        }

        // 6. Gateway enforces token on /preview/*, routes authenticated preview to ProjectDevServer, and blocks /api/* with 403
        val gwBase = "http://127.0.0.1:$gwPort"
        client.newCall(Request.Builder().url("$gwBase/preview/${meta.workspaceId}/index.html").build()).execute().use { resp ->
            assertEquals(401, resp.code)
        }
        val gwPreviewUrl = requireNotNull(runtimeManager.getGatewayPreviewUrl(meta.workspaceId))
        client.newCall(Request.Builder().url(gwPreviewUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("Dev Server Output"))
        }
        client.newCall(Request.Builder().url("$gwBase/api/files").build()).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertTrue(dev.isRunning)
    }

    @Test
    fun `test K - truthful WorkbenchVerifier rejects stubs and unauthenticated endpoints and approves genuine code-server`() = runBlocking {
        // 1. Reject static VS Ultra HTML stub explicitly
        val stubServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val stubPort = stubServer.localPort
        val stubThread = thread {
            runCatching {
                stubServer.accept().use { sock ->
                    val html = "<html><body><h1>VS Ultra Workspace Ready</h1></body></html>"
                    sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${html.length}\r\n\r\n$html".toByteArray())
                }
            }
        }
        val stubOutcome = WorkbenchVerifier.verifyEndpoint("http://127.0.0.1:$stubPort", WorkbenchKind.REMOTE_CODE_SERVER)
        stubServer.close()
        stubThread.join(1000)
        assertFalse(stubOutcome.verified)
        assertEquals(RuntimeLifecycleState.RUNTIME_MISSING, stubOutcome.state)
        assertEquals("STATIC_STUB_REJECTED", stubOutcome.detectedSignature)

        // 2. Detect password-gated 401 code-server -> AUTHENTICATION_REQUIRED
        val authServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val authPort = authServer.localPort
        val authThread = thread {
            runCatching {
                authServer.accept().use { sock ->
                    val html = "<html><title>code-server login</title><body><form action='/login'>password</form></body></html>"
                    sock.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: ${html.length}\r\n\r\n$html".toByteArray())
                }
            }
        }
        val authOutcome = WorkbenchVerifier.verifyEndpoint("http://127.0.0.1:$authPort", WorkbenchKind.REMOTE_CODE_SERVER)
        authServer.close()
        authThread.join(1000)
        assertFalse(authOutcome.verified)
        assertEquals(RuntimeLifecycleState.AUTHENTICATION_REQUIRED, authOutcome.state)

        // 3. Approve genuine code-server / OpenVSCode Server workbench via RuntimeManager.verifyAndPrepareWorkbenchLaunch
        val wbServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val wbPort = wbServer.localPort
        val wbThread = thread {
            runCatching {
                wbServer.accept().use { sock ->
                    val html = "<html><head><title>code-server</title></head><body class='monaco-workbench'><div id='workbench.parts.editor'>vs/workbench</div></body></html>"
                    sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${html.length}\r\n\r\n$html".toByteArray())
                }
            }
        }
        val ghService = GitHubService(context).apply { disconnect() }
        val profile = ServerProfile(
            id = "srv_test_wb",
            name = "Remote Test Code Server",
            url = "http://127.0.0.1:$wbPort",
            mode = ConnectionMode.DIRECT_CODE_SERVER,
            workspaceSlug = "wb-proj",
            projectId = "proj_wb",
            workbenchKind = WorkbenchKind.REMOTE_CODE_SERVER,
            remoteFolderPath = "/workspace/app",
            requiresDevServer = true,
        )
        val verification = runtimeManager.verifyAndPrepareWorkbenchLaunch(profile, ghService)
        wbServer.close()
        wbThread.join(1000)

        assertTrue(verification.workbenchVerified)
        assertEquals(RuntimeLifecycleState.READY, verification.state)
        assertTrue(verification.targetWorkbenchUrl.contains("folder="))
        assertTrue(verification.apiPort > 0 && verification.apiHealthy)
        assertTrue(verification.devServerPort > 0 && verification.devServerHealthy)

        // 4. GitHub Codespaces without token -> AUTHENTICATION_REQUIRED
        val csProfile = ServerProfile(
            id = "srv_cs_test",
            name = "Codespaces",
            url = "https://github.com/codespaces",
            mode = ConnectionMode.GITHUB_CODESPACES,
            workspaceSlug = "codespaces",
            projectId = "proj_cs",
            workbenchKind = WorkbenchKind.GITHUB_CODESPACES,
            requiresDevServer = false,
        )
        val csVerify = runtimeManager.verifyAndPrepareWorkbenchLaunch(csProfile, ghService)
        assertFalse(csVerify.workbenchVerified)
        assertEquals(RuntimeLifecycleState.AUTHENTICATION_REQUIRED, csVerify.state)
    }

    @Test
    fun `test L - isolated AI internal runtime starts separate API and Dev Server ports`() = runBlocking {
        val (aiApiPort, aiDevPort) = runtimeManager.startAiInternalRuntime("ai_isolated_test")
        assertTrue(aiApiPort in 9000..65535)
        assertTrue(aiDevPort in 9000..65535)
        assertNotEquals(aiApiPort, aiDevPort)

        val userMeta = storage.ensureWorkspaceRegistered(EnvironmentScope.USER_FACING, "ai_isolated_test")
        val (userApiPort, userDevPort) = Pair(
            runtimeManager.ensureWorkspaceApi(userMeta.workspaceId, "ai_isolated_test", EnvironmentScope.USER_FACING).getOrThrow().port,
            runtimeManager.startLocalWorkspaceServer(0, "ai_isolated_test", userMeta.projectId, EnvironmentScope.USER_FACING, userMeta.workspaceId).getOrThrow().port,
        )
        assertEquals(4, setOf(aiApiPort, aiDevPort, userApiPort, userDevPort).size)
    }

    @Test
    fun `test M - RuntimeDiagnosticsDialog shows truthful missing runtime and non-VSCode preview option`() {
        val profile = ServerProfile(
            id = "srv_diag",
            name = "Remote Primary",
            url = "",
            mode = ConnectionMode.DIRECT_CODE_SERVER,
            workspaceSlug = "diag-ws",
            projectId = "proj_diag",
            workbenchKind = WorkbenchKind.REMOTE_CODE_SERVER,
        )
        val verification = WorkbenchLaunchVerification(
            profile = profile,
            state = RuntimeLifecycleState.RUNTIME_MISSING,
            workspaceId = "ws_diag-ws",
            workspaceDirPath = "/data/user/0/com.vsultra.app/files/workspaces/diag-ws",
            targetWorkbenchUrl = "",
            workbenchVerified = false,
            apiPort = 9200,
            apiHealthy = true,
            devServerPort = 8100,
            devServerHealthy = true,
            gatewayPort = 8900,
            summaryMessage = "No Workbench server URL configured.",
            remediationSteps = listOf("Enter a genuine Remote code-server URL."),
            diagnosticLogs = listOf("1. Workspace registered"),
        )

        var previewUrlOpened: String? = null
        var retried = false
        composeTestRule.setContent {
            VsUltraTheme {
                RuntimeDiagnosticsDialog(
                    verification = verification,
                    devPreviewUrl = "http://127.0.0.1:8900/preview/ws_diag-ws/index.html",
                    onDismiss = {},
                    onRetry = { retried = true },
                    onSaveRemoteEndpoint = { _, _, _ -> },
                    onOpenAccountHub = {},
                    onLaunchTermux = {},
                    onOpenDevPreview = { previewUrlOpened = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("runtime_diagnostics_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("RUNTIME MISSING").assertIsDisplayed()
        composeTestRule.onNodeWithTag("diag_remote_url_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("diag_open_preview_button").performScrollTo().performClick()
        assertEquals("http://127.0.0.1:8900/preview/ws_diag-ws/index.html", previewUrlOpened)

        composeTestRule.onNodeWithTag("diag_retry_button").performClick()
        assertTrue(retried)
    }

    @Test
    fun `test N - workspace file rename and full-text search work end to end`() {
        storage.writeFile(EnvironmentScope.USER_FACING, "search-ws", "alpha.ts", "const uniqueMarkerValue = 999;\n")
        val hitsBefore = storage.searchWorkspaceFiles(EnvironmentScope.USER_FACING, "search-ws", "uniqueMarkerValue")
        assertEquals(1, hitsBefore.size)
        assertEquals("alpha.ts", hitsBefore[0].relativePath)
        assertEquals(1, hitsBefore[0].lineNumber)

        val renamed = storage.renamePath(EnvironmentScope.USER_FACING, "search-ws", "alpha.ts", "renamed/beta.ts")
        assertTrue(renamed)
        val hitsAfter = storage.searchWorkspaceFiles(EnvironmentScope.USER_FACING, "search-ws", "uniqueMarkerValue")
        assertEquals(1, hitsAfter.size)
        assertEquals("renamed/beta.ts", hitsAfter[0].relativePath)
    }

    @Test
    fun `test O - WebView render process gone recovery switches to software layer and avoids infinite loop`() {
        val firstCrash = evaluateRenderProcessGone(previousCrashCount = 0, didCrash = true)
        assertEquals(1, firstCrash.nextCrashCount)
        assertTrue(firstCrash.shouldAutoRecreate)
        assertTrue(firstCrash.useSoftwareLayer)

        val secondCrash = evaluateRenderProcessGone(previousCrashCount = firstCrash.nextCrashCount, didCrash = false)
        assertEquals(2, secondCrash.nextCrashCount)
        assertFalse(secondCrash.shouldAutoRecreate)
        assertTrue(secondCrash.useSoftwareLayer)
        assertTrue(secondCrash.diagnosticMessage.contains("memory pressure"))
    }

    @Test
    fun `test P - LocalGatewayProxy enforces token auth, rotation, cookie session, and blocks traversal`() = runBlocking {
        val dev = runtimeManager.startLocalWorkspaceServer(0, "gw-sec", "proj_gw_sec", EnvironmentScope.USER_FACING, "ws_gw-sec").getOrThrow()
        val gwPort = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val proxy = LocalGatewayProxy(gwPort, { ws -> if (ws == "ws_gw-sec") dev.port else null }, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))
        proxy.start().getOrThrow()
        try {
            val client = OkHttpClient()
            // 1. Missing token -> 401
            client.newCall(Request.Builder().url("http://127.0.0.1:$gwPort/preview/ws_gw-sec/health").get().build()).execute().use { resp ->
                assertEquals(401, resp.code)
            }
            // 2. Wrong token -> 401
            client.newCall(Request.Builder().url("http://127.0.0.1:$gwPort/preview/ws_gw-sec/health?token=wrong").get().build()).execute().use { resp ->
                assertEquals(401, resp.code)
            }
            // 3. Path traversal / internal route -> 403
            client.newCall(Request.Builder().url("http://127.0.0.1:$gwPort/preview/../api/files").header("Authorization", "Bearer ${proxy.sessionToken}").get().build()).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            // 4. Valid token -> 200 + HttpOnly cookie
            val oldToken = proxy.sessionToken
            var cookieHeader = ""
            client.newCall(Request.Builder().url("http://127.0.0.1:$gwPort/preview/ws_gw-sec/health?token=$oldToken").get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                cookieHeader = resp.header("Set-Cookie").orEmpty()
                assertTrue(cookieHeader.contains("vsultra_gw_session="))
                assertTrue(cookieHeader.contains("HttpOnly"))
            }
            // 5. Token rotation invalidates expired token (grace=0ms)
            proxy.rotateToken(gracePeriodMs = 0L)
            client.newCall(Request.Builder().url("http://127.0.0.1:$gwPort/preview/ws_gw-sec/health?token=$oldToken").get().build()).execute().use { resp ->
                assertEquals(401, resp.code)
            }
        } finally {
            proxy.stop()
        }
    }

    @Test
    fun `test Q - SeparatedBackupManager rejects Zip Slip, scope violation, and corrupted encrypted header`() {
        val sec = OwnerSecurityManager(context, storage)
        val bk = SeparatedBackupManager(storage, sec)

        // 1. Ordinary zip containing internal/ path -> rejected atomically
        val badScopeZip = File(storage.backupsExportDir, "malicious_scope.zip")
        ZipOutputStream(FileOutputStream(badScopeZip)).use { zos ->
            zos.putNextEntry(ZipEntry("internal/secrets.txt"))
            zos.write("hacked".toByteArray())
            zos.closeEntry()
        }
        val scopeRes = bk.restoreBackup(badScopeZip, RestoreConflictPolicy.OVERWRITE, null)
        assertTrue(scopeRes.isFailure)
        assertFalse(File(storage.internalRoot, "secrets.txt").exists())

        // 2. Zip Slip entry -> rejected
        val slipZip = File(storage.backupsExportDir, "malicious_slip.zip")
        ZipOutputStream(FileOutputStream(slipZip)).use { zos ->
            zos.putNextEntry(ZipEntry("workspaces/../../escape.txt"))
            zos.write("escape".toByteArray())
            zos.closeEntry()
        }
        assertTrue(bk.restoreBackup(slipZip, RestoreConflictPolicy.OVERWRITE, null).isFailure)

        // 3. Corrupted .vsuenc header -> rejected safely without OOM/crash
        val badEnc = File(storage.backupsExportDir, "corrupt.vsuenc")
        badEnc.writeBytes(byteArrayOf(0x7F, 0x7F, 0x7F, 0x7F, 1, 2, 3, 4, 5))
        assertTrue(bk.restoreBackup(badEnc, RestoreConflictPolicy.OVERWRITE, "12345678".toCharArray()).isFailure)
    }

    @Test
    fun `test R - AiWorkspaceTools enforces Plan mode, terminal and git confirmations, SSRF guard, and secret redaction`() = runBlocking {
        val spring = SpringRecoveryEngine(storage)
        val tools = AiWorkspaceTools(storage, runtimeManager, spring)

        // 1. Plan mode blocks mutating tools
        val planOut = tools.invokeTool("t1", 1, "create_file", JSONObject().put("path", "x.txt").put("content", "hi"), EnvironmentScope.USER_FACING, "ai-sec", AiExecutionMode.PLAN)
        assertTrue(planOut is ToolExecutionOutcome.Blocked)

        // 2. run_terminal & git_ops(add_commit) require confirmation
        val termOut = tools.invokeTool("t1", 2, "run_terminal", JSONObject().put("command", "ls"), EnvironmentScope.USER_FACING, "ai-sec", AiExecutionMode.STANDARD)
        assertTrue(termOut is ToolExecutionOutcome.NeedsConfirmation)

        val gitOut = tools.invokeTool("t1", 3, "git_ops", JSONObject().put("action", "add_commit").put("message", "test"), EnvironmentScope.USER_FACING, "ai-sec", AiExecutionMode.STANDARD)
        assertTrue(gitOut is ToolExecutionOutcome.NeedsConfirmation)

        // 3. http_request blocks SSRF metadata IP
        val ssrfOut = tools.invokeTool("t1", 4, "http_request", JSONObject().put("url", "http://169.254.169.254/latest/meta-data/"), EnvironmentScope.USER_FACING, "ai-sec", AiExecutionMode.STANDARD)
        assertTrue(ssrfOut is ToolExecutionOutcome.Executed && ssrfOut.output.contains("Blocked SSRF"))

        // 4. Secrets are redacted from tool outputs
        storage.writeFile(EnvironmentScope.USER_FACING, "ai-sec", "leak.txt", "token=ghp_1234567890abcdefghijklmno")
        val readOut = tools.invokeTool("t1", 5, "read_file", JSONObject().put("path", "leak.txt"), EnvironmentScope.USER_FACING, "ai-sec", AiExecutionMode.STANDARD)
        assertTrue(readOut is ToolExecutionOutcome.Executed && !readOut.output.contains("ghp_1234567890"))
    }

    @Test
    fun `test S - GitHubService validates identifiers and handles 401 and 429 responses`() = runBlocking {
        val mockServer = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = mockServer.localPort
        val t = thread {
            repeat(2) { idx ->
                mockServer.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) break
                    }
                    val resp = if (idx == 0) {
                        val body = """{"message":"Bad credentials"}"""
                        "HTTP/1.1 401 Unauthorized\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"message":"rate limit"}"""
                        "HTTP/1.1 429 Too Many Requests\r\nX-RateLimit-Remaining: 0\r\nRetry-After: 60\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    }
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }
        val gh = GitHubService(context, apiBaseUrl = "http://127.0.0.1:$port", oauthBaseUrl = "http://127.0.0.1:$port")
        try {
            assertFalse(gh.isValidRepoFullName("owner/../../etc"))
            assertTrue(gh.isValidRepoFullName("octocat/hello-world"))
            assertFalse(gh.isValidCodespaceName("cs/../bad"))

            val r401 = gh.verifyAndFetchUser("ghp_dummy_test_token_1234567890")
            assertTrue(r401.isFailure)
            assertTrue(r401.exceptionOrNull()?.message?.contains("401") == true)

            gh.saveToken("ghp_dummy_test_token_1234567890", "octocat")
            val r429 = gh.listRepositories()
            assertTrue(r429.isFailure)
            assertTrue(r429.exceptionOrNull()?.message?.contains("rate limit", ignoreCase = true) == true)
        } finally {
            mockServer.close()
            t.join(1000)
        }
    }

    @Test
    fun `test T - Firebase resilience returns MISSING_CONFIG or safe failure when unconfigured`() = runBlocking {
        val repo = FirestoreSyncRepository(null, null)
        assertFalse(repo.isAvailable)
        val res = repo.upsertUserAccount("a@b.com", "Test", "USER", false)
        assertTrue(res.isFailure)
        val avail = checkFirebaseAvailability(context)
        assertTrue(avail == FirebaseAvailabilityState.MISSING_CONFIG || avail == FirebaseAvailabilityState.AVAILABLE)
    }
}
