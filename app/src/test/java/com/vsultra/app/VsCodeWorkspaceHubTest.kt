package com.vsultra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.core.webview.VsCodeDomainPolicy
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.RuntimePortRole
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.screens.isInternalErrorOrBlankUrl
import com.vsultra.app.ui.theme.VsUltraTheme
import com.vsultra.app.ui.workspace.ExtraKeysCatalog
import com.vsultra.app.ui.workspace.VsCodeWorkspaceActivity
import com.vsultra.app.ui.workspace.VsCodeWorkspaceHubScreen
import com.vsultra.app.ui.workspace.isLoopbackUrl
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VsCodeWorkspaceHubTest {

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
        storage = InternalStorageManager(context)
        runtimeManager = RuntimeManager(context, storage)
    }

    @After
    fun tearDown() {
        runtimeManager.shutdownAll()
    }

    @Test
    fun `domain locking keeps github oauth codespaces and localhost in webview and opens external links outside`() {
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("https://github.com/login/oauth/authorize"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("https://expert-space-42.github.dev/?folder=/workspaces/app"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("https://fuzzy-bassoon-8080.app.github.dev/"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("https://vscode.dev/tunnel/mybox"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("https://main.vscode-cdn.net/insider/app.js"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("http://127.0.0.1:8080/?folder=/tmp"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("http://localhost:3000"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("http://[::1]:8080"))
        assertTrue(VsCodeDomainPolicy.shouldStayInsideWebView("about:blank"))

        assertFalse(VsCodeDomainPolicy.shouldStayInsideWebView("chrome-error://chromewebdata/"))
        assertFalse(VsCodeDomainPolicy.shouldStayInsideWebView("https://stackoverflow.com/questions/12345"))
        assertFalse(VsCodeDomainPolicy.shouldStayInsideWebView("https://docs.python.org/3/"))
        assertFalse(VsCodeDomainPolicy.shouldStayInsideWebView("javascript:alert(1)"))

        assertTrue(isInternalErrorOrBlankUrl("chrome-error://chromewebdata/"))
        assertTrue(isInternalErrorOrBlankUrl("data:text/html,<h2>Error</h2>"))
        assertTrue(isInternalErrorOrBlankUrl(""))
        assertFalse(isInternalErrorOrBlankUrl("http://127.0.0.1:8080"))

        assertTrue(isLoopbackUrl("http://127.0.0.1:8080"))
        assertTrue(isLoopbackUrl("http://localhost:3000"))
        assertTrue(isLoopbackUrl("http://[::1]:8080"))
        assertFalse(isLoopbackUrl("https://github.com/codespaces"))
    }

    @Test
    fun `github repo url parser repo codespaces api and one-tap start poll work end to end`() = runBlocking {
        val mockServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = mockServer.localPort

        val serverThread = thread {
            // 1: GET /repos/octocat/hello-world/codespaces
            // 2: GET /user/codespaces/octocat-space-1 (Shutdown)
            // 3: POST /user/codespaces/octocat-space-1/start
            // 4: GET /user/codespaces/octocat-space-1 (Available)
            repeat(4) { step ->
                mockServer.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    val requestLine = reader.readLine().orEmpty()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) break
                    }
                    val body = when (step) {
                        0 -> {
                            assertTrue(requestLine.contains("/repos/octocat/hello-world/codespaces"))
                            """
                            {
                              "codespaces": [
                                {
                                  "name": "octocat-space-1",
                                  "display_name": "Hello Space",
                                  "state": "Shutdown",
                                  "web_url": "https://octocat-space-1.github.dev",
                                  "last_used_at": "2026-12-01T10:00:00Z",
                                  "repository": {"full_name": "octocat/hello-world"},
                                  "git_status": {"ref": "main"},
                                  "machine": {"display_name": "4 cores"}
                                }
                              ]
                            }
                            """.trimIndent()
                        }
                        1 -> {
                            assertTrue(requestLine.contains("GET /user/codespaces/octocat-space-1"))
                            """
                            {
                              "name": "octocat-space-1",
                              "display_name": "Hello Space",
                              "state": "Shutdown",
                              "web_url": "https://octocat-space-1.github.dev",
                              "last_used_at": "2026-12-01T10:00:00Z",
                              "repository": {"full_name": "octocat/hello-world"},
                              "git_status": {"ref": "main"}
                            }
                            """.trimIndent()
                        }
                        2 -> {
                            assertTrue(requestLine.contains("POST /user/codespaces/octocat-space-1/start"))
                            """{"state":"Starting"}"""
                        }
                        else -> {
                            assertTrue(requestLine.contains("GET /user/codespaces/octocat-space-1"))
                            """
                            {
                              "name": "octocat-space-1",
                              "display_name": "Hello Space",
                              "state": "Available",
                              "web_url": "https://octocat-space-1.github.dev",
                              "last_used_at": "2026-12-08T12:00:00Z",
                              "repository": {"full_name": "octocat/hello-world"},
                              "git_status": {"ref": "feature/ui"}
                            }
                            """.trimIndent()
                        }
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }

        val gh = GitHubService(context, apiBaseUrl = "http://127.0.0.1:$port", oauthBaseUrl = "http://127.0.0.1:$port")
        gh.saveToken("ghp_dummy_codespaces_test_token_1234", "octocat")
        try {
            val parsedRepoUrl = gh.parseRepoOrCodespaceUrl("https://github.com/octocat/hello-world.git")
            assertNotNull(parsedRepoUrl)
            assertEquals(GitHubService.ParsedInputKind.REPOSITORY, parsedRepoUrl!!.kind)
            assertEquals("octocat", parsedRepoUrl.owner)
            assertEquals("hello-world", parsedRepoUrl.repo)

            val parsedDirectUrl = gh.parseRepoOrCodespaceUrl("https://octocat-space-1.github.dev")
            assertNotNull(parsedDirectUrl)
            assertEquals(GitHubService.ParsedInputKind.CODESPACE_DIRECT_URL, parsedDirectUrl!!.kind)
            assertEquals("octocat-space-1", parsedDirectUrl.codespaceName)

            val list = gh.listRepoCodespaces(parsedRepoUrl.owner, parsedRepoUrl.repo).getOrThrow()
            assertEquals(1, list.size)
            assertEquals("Shutdown", list[0].state)
            assertEquals("2026-12-01T10:00:00Z", list[0].lastUsedAt)

            val ready = gh.launchCodespaceAndWaitReady(
                name = list[0].name,
                maxPolls = 3,
                pollDelayMs = 20L,
            ).getOrThrow()
            assertEquals("Available", ready.state)
            assertEquals("https://octocat-space-1.github.dev", ready.webUrl)
            assertEquals("feature/ui", ready.branch)
        } finally {
            mockServer.close()
            serverThread.join(2000)
        }
    }

    @Test
    fun `local code-server orchestrator allocates non-reserved port emits qemu hostfwd and wires ai tool`() = runBlocking {
        val allocated = runtimeManager.scanFreeLocalPort(preferredPort = 8085)
        assertTrue(allocated in 1024..65535)
        assertNotEquals(8085, allocated)

        assertEquals("hostfwd=tcp:127.0.0.1:8082-:8080", runtimeManager.buildQemuHostFwdSpec(8082, 8080))

        val session = runtimeManager.startLocalCodeServerWorkspace(
            scope = EnvironmentScope.USER_FACING,
            workspaceSlug = "hub-local",
            preferredPort = 8085,
            wakeLockEnabled = false,
            mode = WorkspaceHubMode.AI_LOCALHOST,
        )
        assertNotEquals(8085, session.port)
        assertTrue(session.workbenchUrl.startsWith("http://127.0.0.1:${session.port}"))
        assertTrue(session.launchCommand.contains("--auth none --bind-addr 127.0.0.1:${session.port}"))
        assertTrue(session.hostFwdSpec.contains("hostfwd=tcp:127.0.0.1:${session.port}-:8080"))

        val entry = runtimeManager.registry.records.value.firstOrNull {
            it.workspaceSlug == "hub-local" && it.role == RuntimePortRole.WORKBENCH
        }
        assertNotNull(entry)
        assertEquals(session.port, entry!!.allocatedPort)

        val spring = SpringRecoveryEngine(storage)
        val tools = AiWorkspaceTools(storage, runtimeManager, spring)
        assertTrue("launch_localhost_workspace" in tools.allToolNames)

        val planOutcome = tools.invokeTool(
            taskId = "t_hub",
            stepIndex = 1,
            toolName = "launch_localhost_workspace",
            args = JSONObject(),
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = "hub-local",
            executionMode = AiExecutionMode.PLAN,
        )
        assertTrue(planOutcome is ToolExecutionOutcome.Blocked)

        val execOutcome = tools.invokeTool(
            taskId = "t_hub",
            stepIndex = 2,
            toolName = "launch_localhost_workspace",
            args = JSONObject().put("port", 8081),
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = "hub-local",
            executionMode = AiExecutionMode.STANDARD,
        )
        assertTrue(execOutcome is ToolExecutionOutcome.Executed)
        val output = (execOutcome as ToolExecutionOutcome.Executed).output
        assertTrue(output.contains("http://127.0.0.1:"))
        assertTrue(output.contains("QEMU: hostfwd=tcp:127.0.0.1:"))

        // Verify truthful HTTP readiness, fallback preview URL, and non-stealing requested port (8100)
        val requested8100 = runtimeManager.startLocalCodeServerWorkspace(
            scope = EnvironmentScope.USER_FACING,
            workspaceSlug = "hub-port-8100",
            preferredPort = 8100,
        )
        assertEquals(8100, requested8100.port)
        assertFalse(requested8100.httpReady)
        assertTrue(requested8100.startupDiagnostics.isNotBlank())
        assertNotNull(requested8100.fallbackPreviewUrl)
        assertTrue(runtimeManager.probeHttpListening(requested8100.fallbackPreviewUrl!!))
    }

    @Test
    fun `chromeless vscode workspace hub renders extra keys without browser chrome and opens edge drawer`() {
        val intent = VsCodeWorkspaceActivity.createIntent(
            context = context,
            url = "http://127.0.0.1:8080",
            mode = WorkspaceHubMode.AI_LOCALHOST,
            workspaceSlug = "hub-ui-test",
        )
        assertEquals("http://127.0.0.1:8080", intent.getStringExtra(VsCodeWorkspaceActivity.EXTRA_URL))
        assertEquals(WorkspaceHubMode.AI_LOCALHOST.name, intent.getStringExtra(VsCodeWorkspaceActivity.EXTRA_WORKSPACE_MODE))

        assertEquals(
            listOf("ESC", "TAB", "CTRL", "ALT", "{", "}", "[", "]", "(", ")", "|", "/", "\\"),
            ExtraKeysCatalog.defaultKeys.map { it.label },
        )

        composeTestRule.setContent {
            VsUltraTheme {
                VsCodeWorkspaceHubScreen(
                    initialUrl = "http://127.0.0.1:8080",
                    workspaceSlug = "hub-ui-test",
                    initialMode = WorkspaceHubMode.AI_LOCALHOST,
                    onExit = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vscode_workspace_hub_root").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vscode_chromeless_webview").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_keys_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_key_esc").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_key_tab").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_key_ctrl").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_key_backslash").performScrollTo().assertIsDisplayed()

        // Collapse & re-expand extra keys bar
        composeTestRule.onNodeWithTag("extra_keys_toggle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("EXTRA KEYS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("extra_keys_toggle").performClick()
        composeTestRule.waitForIdle()

        // Open swipe-in edge drawer from handle and confirm all 4 workspace modes & session switches
        composeTestRule.onNodeWithTag("workspace_edge_handle").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("workspace_mode_drawer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_mode_github_codespaces").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_mode_ai_localhost").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_mode_builtin_terminal").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_mode_port_preview").assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_desktop_ua_switch").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_extra_keys_switch").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("drawer_wakelock_switch").performScrollTo().assertIsDisplayed()
    }
}
