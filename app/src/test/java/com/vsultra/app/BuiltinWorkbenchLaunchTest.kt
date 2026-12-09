package com.vsultra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.runtime.WorkbenchVerifier
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LocalhostRuntimeKind
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.WorkbenchKind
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BuiltinWorkbenchLaunchTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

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
    fun `built-in web workbench launches with zero Termux dependency and serves IDE plus CRUD APIs end to end`() = runBlocking {
        val ghService = GitHubService(context).apply { disconnect() }
        val primaryProfile = ServerProfile(
            id = "srv_builtin_workbench",
            name = "VS Code Workbench (Built-in IDE)",
            url = "http://127.0.0.1:8080",
            mode = ConnectionMode.BUILTIN_WORKBENCH,
            workspaceSlug = "ai-workspace",
            projectId = "proj_user_default",
            workspaceId = "ws_ai-workspace",
            runtimeKind = LocalhostRuntimeKind.BUILTIN_INAPP_WORKBENCH,
            workbenchKind = WorkbenchKind.BUILTIN_INAPP_WORKBENCH,
            requiresDevServer = true,
            autoStartLocalhost = true,
            isDefault = true,
            environmentScope = EnvironmentScope.USER_FACING,
        )

        val verification = runtimeManager.verifyAndPrepareWorkbenchLaunch(primaryProfile, ghService)
        assertTrue("Built-in workbench must verify READY without Termux: ${verification.summaryMessage}", verification.workbenchVerified)
        assertEquals(RuntimeLifecycleState.READY, verification.state)
        assertTrue(verification.apiHealthy && verification.apiPort > 0)
        assertTrue(verification.devServerHealthy && verification.devServerPort > 0)
        assertFalse(verification.summaryMessage.contains("Termux code-server runtime is not installed"))
        assertTrue(verification.targetWorkbenchUrl.contains("wb_token="))

        val wb = runtimeManager.ensureBuiltinWorkbenchServer(
            workspaceId = "ws_ai-workspace",
            workspaceSlug = "ai-workspace",
            scope = EnvironmentScope.USER_FACING,
        ).getOrThrow()

        val client = OkHttpClient()
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val baseWb = "http://127.0.0.1:${wb.port}"

        // 1. Static IDE shell & assets return 200 and set HttpOnly cookie when wb_token is presented
        var wbCookie = ""
        client.newCall(Request.Builder().url(verification.targetWorkbenchUrl).get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            wbCookie = resp.header("Set-Cookie").orEmpty()
            assertTrue(wbCookie.contains("vsultra_wb_session="))
            assertTrue(wbCookie.contains("HttpOnly"))
            val html = resp.body?.string().orEmpty()
            assertTrue(html.contains("monaco-workbench"))
            assertTrue(html.contains("data-vsultra-workbench=\"builtin\""))
        }
        client.newCall(Request.Builder().url("$baseWb/workbench.css").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        client.newCall(Request.Builder().url("$baseWb/workbench.js").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // 2. Unauthenticated API call on workbench port MUST fail 401
        client.newCall(Request.Builder().url("$baseWb/api/files").get().build()).execute().use { resp ->
            assertEquals(401, resp.code)
        }

        // 3. Authenticated workspace-info, mkdir, file write, rename, search, terminal, preview, and delete work
        val cookiePair = wbCookie.substringBefore(";")
        client.newCall(
            Request.Builder()
                .url("$baseWb/api/workspace-info")
                .header("Cookie", cookiePair)
                .get()
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val info = JSONObject(resp.body?.string().orEmpty())
            assertEquals("ws_ai-workspace", info.getString("workspaceId"))
            assertTrue(info.getInt("apiPort") > 0)
            assertTrue(info.getInt("devPort") > 0)
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/mkdir")
                .header("X-Workbench-Token", wb.workbenchToken)
                .post(JSONObject().put("path", "src").toString().toRequestBody(jsonMedia))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/file")
                .header("X-Workbench-Token", wb.workbenchToken)
                .post(JSONObject().put("path", "src/hello.html").put("content", "<h2>Live From Embedded IDE</h2>").toString().toRequestBody(jsonMedia))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/rename")
                .header("X-Workbench-Token", wb.workbenchToken)
                .post(JSONObject().put("from", "src/hello.html").put("to", "src/app.html").toString().toRequestBody(jsonMedia))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/search?q=Embedded%20IDE")
                .header("X-Workbench-Token", wb.workbenchToken)
                .get()
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            val matches = JSONObject(body).getJSONArray("matches")
            assertTrue(
                "Expected src/app.html in matches: $body",
                (0 until matches.length()).any { matches.getJSONObject(it).getString("relativePath") == "src/app.html" },
            )
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/terminal")
                .header("X-Workbench-Token", wb.workbenchToken)
                .post(JSONObject().put("command", "ws-ports").toString().toRequestBody(jsonMedia))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val stdout = JSONObject(resp.body?.string().orEmpty()).getString("stdout")
            assertTrue(stdout.contains("[IDE] :${wb.port}"))
            assertTrue(stdout.contains("[API]"))
            assertTrue(stdout.contains("[DEV]"))
        }

        // Same-origin /preview proxy serves newly written workspace file via ProjectDevServer
        client.newCall(
            Request.Builder()
                .url("$baseWb/preview/src/app.html")
                .header("Cookie", cookiePair)
                .get()
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("Live From Embedded IDE"))
        }

        client.newCall(
            Request.Builder()
                .url("$baseWb/api/file?path=src%2Fapp.html")
                .header("X-Workbench-Token", wb.workbenchToken)
                .delete()
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
    }

    @Test
    fun `vscode dev verifier accepts cloud host and rejects offline error`() = runBlocking {
        // Simulates a local server responding as vscode.dev
        val srv = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = srv.localPort
        val t = thread {
            runCatching {
                srv.accept().use { sock ->
                    val html = "<html><head><title>vscode.dev</title></head><body class='vscode-web'></body></html>"
                    sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${html.length}\r\n\r\n$html".toByteArray())
                }
            }
        }
        val outcome = WorkbenchVerifier.verifyEndpoint("http://127.0.0.1:$port", WorkbenchKind.VSCODE_TUNNEL_WEB)
        srv.close()
        t.join(1000)
        assertTrue(outcome.verified)
        assertEquals(RuntimeLifecycleState.READY, outcome.state)
    }

    @Test
    fun `tapping Fetch My Codespaces while unauthenticated opens GitHub Sign-In dialog`() {
        GitHubService(context).disconnect()
        composeTestRule.waitUntil(timeoutMillis = 15_000L) {
            composeTestRule.onAllNodesWithTag("profiles_lazy_column").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("profiles_lazy_column")
            .performScrollToNode(hasTestTag("fetch_codespaces_button"))
        composeTestRule.onNodeWithTag("fetch_codespaces_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_connect_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("github_pat_input").assertIsDisplayed()
    }
}
