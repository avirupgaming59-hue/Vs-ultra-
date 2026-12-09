package com.vsultra.app

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.firebase.FirestoreSyncRepository
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.OfficialRuntimeInstallState
import com.vsultra.app.core.runtime.OfficialVsCodeInstaller
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.runtime.WorkbenchVerifier
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.ConnectionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.ui.screens.ProfilesScreen
import com.vsultra.app.ui.theme.VsUltraTheme
import com.vsultra.app.viewmodel.VsUltraViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class OfficialVsCodeLaunchTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var storage: InternalStorageManager
    private lateinit var runtimeManager: RuntimeManager
    private val sockets = mutableListOf<ServerSocket>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "workspaces").deleteRecursively()
        File(context.filesDir, "internal").deleteRecursively()
        File(context.filesDir, "runtime").deleteRecursively()
        storage = InternalStorageManager(context)
        runtimeManager = RuntimeManager(context, storage)
    }

    @After
    fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        runtimeManager.shutdownAll()
    }

    private fun startHttpServer(
        handler: (path: String) -> Triple<Int, String, ByteArray>,
    ): Int {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        sockets += server
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        val path = reqLine.split(" ").getOrElse(1) { "/" }
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) break
                        }
                        val (code, mime, body) = handler(path)
                        val hdr = (
                            "HTTP/1.1 $code OK\r\n" +
                                "Content-Type: $mime\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray()
                        sock.getOutputStream().apply {
                            write(hdr)
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    private fun buildTarGzArchive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            for ((name, data) in entries) {
                val hdr = ByteArray(512)
                val nameBytes = name.toByteArray(Charsets.UTF_8)
                System.arraycopy(nameBytes, 0, hdr, 0, minOf(nameBytes.size, 100))
                System.arraycopy("0000755\u0000".toByteArray(), 0, hdr, 100, 8)
                System.arraycopy("0000000\u0000".toByteArray(), 0, hdr, 108, 8)
                System.arraycopy("0000000\u0000".toByteArray(), 0, hdr, 116, 8)
                val sizeStr = "%011o\u0000".format(data.size)
                System.arraycopy(sizeStr.toByteArray(), 0, hdr, 124, 12)
                System.arraycopy("00000000000\u0000".toByteArray(), 0, hdr, 136, 12)
                for (i in 148 until 156) hdr[i] = ' '.code.toByte()
                hdr[156] = '0'.code.toByte()
                val sum = hdr.sumOf { it.toInt() and 0xFF }
                val chkStr = "%06o\u0000 ".format(sum)
                System.arraycopy(chkStr.toByteArray(), 0, hdr, 148, 8)
                gz.write(hdr)
                gz.write(data)
                val rem = data.size % 512
                if (rem != 0) gz.write(ByteArray(512 - rem))
            }
            gz.write(ByteArray(1024))
        }
        return baos.toByteArray()
    }

    @Test
    fun `fake built-in HTML editor assets are removed and vscode_dev is default ready`() {
        val workbenchAssets = context.assets.list("workbench").orEmpty()
        assertTrue("Fake HTML editor assets/workbench must be deleted", workbenchAssets.isEmpty())

        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = VsUltraViewModel(app, FirestoreSyncRepository.safeCreate(app))
        val active = vm.activeProfile()
        assertEquals("srv_vscode_dev", active.id)
        assertEquals("https://vscode.dev", active.url)
        assertEquals(WorkbenchKind.VSCODE_TUNNEL_WEB, active.workbenchKind)
        assertEquals(ConnectionMode.VSCODE_DEV, active.mode)
        assertEquals(RuntimeLifecycleState.READY, active.runtimeState)
    }

    @Test
    fun `workbench verifier rejects static HTML stubs and accepts genuine official VS Code HTML`() = runBlocking {
        val port = startHttpServer { path ->
            when (path) {
                "/stub" -> Triple(
                    200,
                    "text/html",
                    "<html><title>VS Ultra Workspace Ready</title><body>Static preview</body></html>".toByteArray(),
                )
                "/genuine" -> Triple(
                    200,
                    "text/html",
                    """
                    <!doctype html>
                    <html>
                    <head><title>Visual Studio Code</title></head>
                    <body class="monaco-workbench">
                    <script src="./static/out/vs/loader.js"></script>
                    <script src="./static/out/vs/workbench/workbench.web.main.js"></script>
                    </body>
                    </html>
                    """.trimIndent().toByteArray(),
                )
                else -> Triple(404, "text/plain", "Not found".toByteArray())
            }
        }

        val stubProbe = WorkbenchVerifier.verifyEndpoint("http://127.0.0.1:$port/stub", WorkbenchKind.LOCAL_OFFICIAL_VSCODE)
        assertFalse("Static stub page must NEVER be verified as VS Code", stubProbe.verified)
        assertEquals(RuntimeLifecycleState.RUNTIME_MISSING, stubProbe.state)

        val genuineProbe = WorkbenchVerifier.verifyEndpoint("http://127.0.0.1:$port/genuine", WorkbenchKind.LOCAL_OFFICIAL_VSCODE)
        assertTrue("Genuine VS Code workbench markers must verify cleanly", genuineProbe.verified)
        assertEquals(RuntimeLifecycleState.READY, genuineProbe.state)

        val missingLocal = ServerProfile(
            id = "srv_test_local",
            name = "Local Official VS Code",
            url = "http://127.0.0.1:19876",
            mode = ConnectionMode.LOCAL_OFFICIAL_VSCODE,
            workspaceSlug = "test-local",
            projectId = "proj_test_local",
            workbenchKind = WorkbenchKind.LOCAL_OFFICIAL_VSCODE,
            requiresDevServer = false,
            environmentScope = EnvironmentScope.USER_FACING,
        )
        val verification = runtimeManager.verifyAndPrepareWorkbenchLaunch(missingLocal, GitHubService(context))
        assertFalse(verification.workbenchVerified)
        assertEquals(RuntimeLifecycleState.RUNTIME_MISSING, verification.state)
    }

    @Test
    fun `unauthenticated fetch codespaces or repo url paste immediately opens github sign-in dialog`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val gh = GitHubService(app)
        gh.disconnect()
        val vm = VsUltraViewModel(app, FirestoreSyncRepository.safeCreate(app))
        vm.disconnectGitHub()

        composeTestRule.setContent {
            VsUltraTheme {
                val profiles = vm.profiles.collectAsStateWithLifecycle().value
                val activeId = vm.activeProfileId.collectAsStateWithLifecycle().value
                val statuses = vm.serverStatuses.collectAsStateWithLifecycle().value
                val registry = vm.runtimeRegistryEntries.collectAsStateWithLifecycle().value
                val verifying = vm.isVerifyingLaunch.collectAsStateWithLifecycle().value
                val codespaces = vm.codespaces.collectAsStateWithLifecycle().value
                val ghUser = vm.gitHubUsername.collectAsStateWithLifecycle().value
                ProfilesScreen(
                    viewModel = vm,
                    profiles = profiles,
                    activeProfileId = activeId,
                    serverStatuses = statuses,
                    runtimeRegistryEntries = registry,
                    isVerifyingLaunch = verifying,
                    codespaces = codespaces,
                    gitHubUsername = ghUser,
                    onLaunchWorkspace = { _, _ -> },
                )
            }
        }
        composeTestRule.waitForIdle()

        // 1. Scroll to Codespaces Hub & tap Fetch My Codespaces without a token -> dialog opens immediately
        composeTestRule.onNodeWithTag("profiles_lazy_column").performScrollToNode(hasTestTag("codespaces_hub_card"))
        composeTestRule.onNodeWithTag("codespace_repo_input").performTextInput("https://github.com/octocat/hello-world")
        composeTestRule.onNodeWithTag("fetch_codespaces_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("github_connect_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("github_pat_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("github_tab_device_flow").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("github_device_client_id_input").assertIsDisplayed()
    }

    @Test
    fun `official vs code installer downloads extracts binary sets execute bit and blocks tar-slip`() = runBlocking {
        val validTarGz = buildTarGzArchive(
            listOf(
                "vscode-cli/code" to "#!/system/bin/sh\necho official-vscode\n".toByteArray(),
            ),
        )
        val maliciousTarGz = buildTarGzArchive(
            listOf(
                "../../evil/code" to "bad".toByteArray(),
            ),
        )

        val port = startHttpServer { path ->
            when (path) {
                "/vscode-cli.tar.gz" -> Triple(200, "application/gzip", validTarGz)
                "/malicious.tar.gz" -> Triple(200, "application/gzip", maliciousTarGz)
                else -> Triple(404, "text/plain", ByteArray(0))
            }
        }

        val installer = OfficialVsCodeInstaller(context)
        val res = installer.installFromTarGzUrl("http://127.0.0.1:$port/vscode-cli.tar.gz")
        assertTrue("Expected installFromTarGzUrl to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val bin = res.getOrThrow()
        assertTrue(bin.exists())
        assertTrue(bin.canExecute())
        assertEquals("code", bin.name)
        assertNotNull(installer.findInstalledBinary())
        assertTrue(installer.installState.value is OfficialRuntimeInstallState.Installed)

        // Malicious traversal archive fails cleanly without writing anything outside runtimeDir
        val badRes = installer.installFromTarGzUrl("http://127.0.0.1:$port/malicious.tar.gz")
        assertTrue("Malicious Tar-Slip archive must be rejected", badRes.isFailure)
    }
}
