package com.vsultra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.agent.AgentBrowserSubsystem
import com.vsultra.app.core.agent.AndroidBuildDoctor
import com.vsultra.app.core.agent.AutonomousCodingAgent
import com.vsultra.app.core.agent.BackgroundProcessManager
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.agent.TaskPlanManager
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.BrowserVerifySnapshot
import com.vsultra.app.domain.BuildDoctorReport
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PlanChecklistStatus
import com.vsultra.app.domain.PlanTaskItem
import com.vsultra.app.domain.SpringPhase
import com.vsultra.app.domain.TaskPlan
import com.vsultra.app.domain.WorkflowApproach
import com.vsultra.app.ui.components.AgentInspectorBottomSheet
import com.vsultra.app.ui.theme.VsUltraTheme
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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
class AutonomousCodingAgentTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var storage: InternalStorageManager
    private lateinit var runtime: RuntimeManager
    private lateinit var spring: SpringRecoveryEngine
    private lateinit var memoryEngine: PersistentMemoryEngine
    private lateinit var skillRegistry: SkillRegistryManager
    private lateinit var browserSubsystem: AgentBrowserSubsystem
    private lateinit var buildDoctor: AndroidBuildDoctor
    private lateinit var taskPlanManager: TaskPlanManager
    private lateinit var backgroundProcessManager: BackgroundProcessManager
    private lateinit var tools: AiWorkspaceTools
    private lateinit var autonomousAgent: AutonomousCodingAgent

    private val activeSockets = mutableListOf<ServerSocket>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "workspaces").deleteRecursively()
        File(context.filesDir, "internal").deleteRecursively()
        storage = InternalStorageManager(context)
        runtime = RuntimeManager(context, storage)
        spring = SpringRecoveryEngine(storage)
        memoryEngine = PersistentMemoryEngine(context, storage)
        skillRegistry = SkillRegistryManager(storage)
        browserSubsystem = AgentBrowserSubsystem()
        buildDoctor = AndroidBuildDoctor(storage, runtime, browserSubsystem)
        taskPlanManager = TaskPlanManager()
        backgroundProcessManager = BackgroundProcessManager(storage)
        tools = AiWorkspaceTools(
            storage = storage,
            runtime = runtime,
            spring = spring,
            memoryEngine = memoryEngine,
            skillRegistry = skillRegistry,
            browserSubsystem = browserSubsystem,
            buildDoctor = buildDoctor,
            taskPlanManager = taskPlanManager,
            backgroundProcessManager = backgroundProcessManager,
        )
        autonomousAgent = AutonomousCodingAgent(
            storage = storage,
            runtime = runtime,
            spring = spring,
            memoryEngine = memoryEngine,
            skillRegistry = skillRegistry,
            browserSubsystem = browserSubsystem,
            buildDoctor = buildDoctor,
            taskPlanManager = taskPlanManager,
            backgroundProcessManager = backgroundProcessManager,
        )
    }

    @After
    fun tearDown() {
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        backgroundProcessManager.stopAll()
        runtime.shutdownAll()
    }

    private fun startMockHttpServer(handler: (path: String) -> Triple<Int, String, String>): Int {
        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        activeSockets += serverSocket
        thread(isDaemon = true) {
            while (!serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        val path = requestLine.split(" ").getOrElse(1) { "/" }
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val (code, contentType, body) = handler(path)
                        val bodyBytes = body.toByteArray(Charsets.UTF_8)
                        val statusText = when (code) {
                            200 -> "OK"
                            404 -> "Not Found"
                            else -> "Error"
                        }
                        val headerBytes = (
                            "HTTP/1.1 $code $statusText\r\n" +
                                "Content-Type: $contentType; charset=utf-8\r\n" +
                                "Content-Length: ${bodyBytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8)
                        sock.getOutputStream().apply {
                            write(headerBytes)
                            write(bodyBytes)
                            flush()
                        }
                    }
                }
            }
        }
        return serverSocket.localPort
    }

    @Test
    fun test01_precisionTools_globGrepExactPatchCrlfAndConfirmationGates() {
        runBlocking {
        val slug = "precision-ws"
        val crlfSource = "export function alpha() {\r\n  return 1;\r\n}\r\nexport function helper() {\r\n  return 1;\r\n}\r\n"
        storage.writeFile(EnvironmentScope.USER_FACING, slug, "src/app.ts", crlfSource)
        storage.writeFile(EnvironmentScope.USER_FACING, slug, "src/styles.css", "body { color: #fff; }\n")

        // 1. glob_files matches nested TypeScript file only
        val globOut = tools.invokeTool(
            "t_prec", 1, "glob_files",
            JSONObject().put("pattern", "**/*.ts"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed
        assertTrue(globOut.output.contains("src/app.ts"))
        assertFalse(globOut.output.contains("styles.css"))

        // 2. grep_search finds exact line number
        val grepOut = tools.invokeTool(
            "t_prec", 2, "grep_search",
            JSONObject().put("pattern", "function helper"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed
        assertTrue(grepOut.output.contains("src/app.ts:4:"))

        // 3. Ambiguous unique anchor rejected (duplicate 'return 1;')
        val ambiguousPatch = tools.invokeTool(
            "t_prec", 3, "apply_exact_patch",
            JSONObject()
                .put("path", "src/app.ts")
                .put("oldText", "  return 1;")
                .put("newText", "  return 42;"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed
        assertTrue(ambiguousPatch.output.contains("Ambiguous anchor"))

        // 4. Unique anchor preserves CRLF (\r\n) and indentation cleanly
        val uniquePatch = tools.invokeTool(
            "t_prec", 4, "apply_exact_patch",
            JSONObject()
                .put("path", "src/app.ts")
                .put("oldText", "export function helper() {\n  return 1;\n}")
                .put("newText", "export function helper() {\n  return 42;\n}"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed
        assertTrue(uniquePatch.output.contains("CRLF preserved"))
        val updatedContent = storage.readFile(EnvironmentScope.USER_FACING, slug, "src/app.ts")
        assertTrue(updatedContent.contains("return 42;\r\n"))
        assertTrue(updatedContent.contains("\r\n"))

        // 5. Rollback restores exact pre-edit CRLF content
        val rollbackOut = tools.invokeTool(
            "t_prec", 5, "rollback_last_edit",
            JSONObject().put("path", "src/app.ts"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed
        assertTrue(rollbackOut.output.contains("Rolled back"))
        assertEquals(crlfSource, storage.readFile(EnvironmentScope.USER_FACING, slug, "src/app.ts"))

        // 6. Plan Mode blocks mutating patch and mutating pty_shell_exec / browser_use click require confirmation
        val planBlocked = tools.invokeTool(
            "t_prec", 6, "apply_exact_patch",
            JSONObject().put("path", "src/app.ts").put("oldText", "return 1;").put("newText", "return 2;"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.PLAN,
        )
        assertTrue(planBlocked is ToolExecutionOutcome.Blocked)

        val ptyGate = tools.invokeTool(
            "t_prec", 7, "pty_shell_exec",
            JSONObject().put("command", "rm -rf build/"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        )
        assertTrue(ptyGate is ToolExecutionOutcome.NeedsConfirmation)

        val browserGate = tools.invokeTool(
            "t_prec", 8, "browser_use",
            JSONObject().put("action", "click").put("selector", "#submit"),
            EnvironmentScope.USER_FACING, slug, AiExecutionMode.STANDARD,
        )
        assertTrue(browserGate is ToolExecutionOutcome.NeedsConfirmation)
        }
    }

    @Test
    fun test02_androidBuildDoctor_diagnosesWithLiveDocsAndAutoFixesGradleWrapper() {
        runBlocking {
        val slug = "broken-gradle-proj"
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            slug,
            "gradle/libs.versions.toml",
            """
            [versions]
            agp = "8.9.1"
            kotlin = "2.1.20"
            """.trimIndent(),
        )
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            slug,
            "gradle/wrapper/gradle-wrapper.properties",
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.2-bin.zip\n",
        )
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            slug,
            "gradle.properties",
            "org.gradle.caching=true\n",
        )

        var port = 0
        port = startMockHttpServer { path ->
            when {
                path.startsWith("/search") -> {
                    val json = JSONObject().put(
                        "results",
                        JSONArray().put(
                            JSONObject()
                                .put("title", "AGP 8.9 Release Notes")
                                .put("url", "http://127.0.0.1:$port/docs/agp-8-9.html")
                                .put("snippet", "AGP 8.9 requires Gradle 8.11.1 and JDK 17+"),
                        ),
                    )
                    Triple(200, "application/json", json.toString())
                }
                path.startsWith("/docs/") -> {
                    val html = """
                        <html><head><title>AGP Matrix</title><script>console.log('ignore');</script></head>
                        <body><h1>Android Gradle Plugin 8.9 Matrix</h1><p>Minimum Gradle version is 8.11.1.</p></body></html>
                    """.trimIndent()
                    Triple(200, "text/html", html)
                }
                else -> Triple(404, "text/plain", "Not found")
            }
        }

        val mockBrowser = AgentBrowserSubsystem(searchEndpointOverride = "http://127.0.0.1:$port/search")
        val mockDoctor = AndroidBuildDoctor(storage, runtime, mockBrowser)

        val (report, docsSnippet) = mockDoctor.diagnoseWithLiveLookup(
            EnvironmentScope.USER_FACING,
            slug,
            errorLog = "Minimum supported Gradle version is 8.11.1. Current version is 8.2.",
        )
        assertTrue(report.issues.any { it.contains("AGP 8.9.1 requires Gradle >= 8.11.1") })
        assertTrue(docsSnippet.contains("AGP 8.9 Release Notes"))
        assertTrue(docsSnippet.contains("Android Gradle Plugin 8.9 Matrix"))

        val fixedReport = mockDoctor.applySafeFixesAndVerify(
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = slug,
            runGradleVerify = false,
        )
        assertTrue(fixedReport.autoFixesApplied.any { it.contains("8.11.1") })
        assertTrue(fixedReport.autoFixesApplied.any { it.contains("org.gradle.jvmargs=-Xmx2048m") })
        val fixedWrapper = storage.readFile(EnvironmentScope.USER_FACING, slug, "gradle/wrapper/gradle-wrapper.properties")
        val fixedProps = storage.readFile(EnvironmentScope.USER_FACING, slug, "gradle.properties")
        assertTrue(fixedWrapper.contains("gradle-8.11.1-bin.zip"))
        assertTrue(fixedProps.contains("org.gradle.jvmargs=-Xmx2048m"))
        }
    }

    @Test
    fun test03_agentBrowserSubsystem_verifiesLocalhostOverlaysMarkdownAndSsrfGuard() {
        runBlocking {
        val port = startMockHttpServer { path ->
            when (path) {
                "/healthy" -> Triple(
                    200,
                    "text/html",
                    "<html><head><title>Healthy App</title><script>bad()</script></head><body><h1>Dashboard Ready</h1><p>All widgets active.</p></body></html>",
                )
                "/broken-vite" -> Triple(
                    200,
                    "text/html",
                    "<html><head><title>Vite App</title></head><body><div class=\"vite-error-overlay\">Failed to compile src/Main.tsx</div></body></html>",
                )
                else -> Triple(404, "text/plain", "Not found")
            }
        }

        val healthySnap = browserSubsystem.verifyLocalhostOrNavigate("http://127.0.0.1:$port/healthy").getOrThrow()
        assertEquals(200, healthySnap.httpCode)
        assertEquals("Healthy App", healthySnap.title)
        assertTrue(healthySnap.domReady)
        assertTrue(healthySnap.runtimeOverlaysDetected.isEmpty())
        assertTrue(healthySnap.visibleTextPreview.contains("# Dashboard Ready"))
        assertFalse(healthySnap.visibleTextPreview.contains("bad()"))

        val brokenSnap = browserSubsystem.verifyLocalhostOrNavigate("http://127.0.0.1:$port/broken-vite").getOrThrow()
        assertFalse(brokenSnap.domReady)
        assertTrue(brokenSnap.runtimeOverlaysDetected.any { it.contains("Vite") })

        // SSRF protections: block cloud metadata and cleartext external HTTP
        val ssrfMetadata = browserSubsystem.fetchDocs("http://169.254.169.254/latest/meta-data/")
        assertTrue(ssrfMetadata.isFailure)
        val ssrfHttp = browserSubsystem.fetchDocs("http://example.com/docs")
        assertTrue(ssrfHttp.isFailure)
        }
    }

    @Test
    fun test04_persistentMemoryEngine_recallsAcrossSessionsAndRedactsSecrets() {
        runBlocking {
        memoryEngine.recordToolObservation(
            sessionId = "sess_1",
            workspaceScope = "USER_FACING:my-proj",
            toolName = "run_terminal",
            target = "git status",
            rawOutput = "token=ghp_SecretToken999999999999999999 and Gradle aapt2 failed on arm64",
            tags = "gradle,arm64",
        )
        memoryEngine.upsertUserProjectMemory(
            scopeKey = "my-proj",
            category = "toolchain",
            key = "package_manager",
            value = "pnpm",
        )
        memoryEngine.linkGraphEdge(
            fromNode = "Aapt2Arm64DaemonCrash",
            relation = "FIXED_BY",
            toNode = "gradle.properties#android.aapt2FromMavenOverride",
            rationale = "Override x86_64 Maven aapt2 with local Termux ARM64 binary",
            verifiedFix = "./gradlew assembleDebug exit=0",
            workspaceSlug = "my-proj",
        )

        // Instantiate a brand-new engine pointing at the same SQLite DB to verify cross-session persistence
        val newSessionMemory = PersistentMemoryEngine(context, storage)
        val obsHits = newSessionMemory.searchHybrid("aapt2", limit = 5)
        assertTrue(obsHits.isNotEmpty())
        assertFalse(obsHits.any { it.summary.contains("ghp_SecretToken999999999999999999") })
        assertTrue(obsHits.any { it.summary.contains("[REDACTED_TOKEN]") || it.summary.contains("aapt2") })

        val graphEdges = newSessionMemory.queryRelatedGraph("aapt2", limit = 5)
        assertTrue(graphEdges.any { it.fromNode == "Aapt2Arm64DaemonCrash" && it.relation == "FIXED_BY" })

        val sessionCtx = newSessionMemory.buildSessionStartContext("my-proj", "aapt2")
        assertTrue(sessionCtx.contains("package_manager"))
        assertTrue(sessionCtx.contains("pnpm"))
        assertTrue(sessionCtx.contains("Aapt2Arm64DaemonCrash"))
        }
    }

    @Test
    fun test05_skillsImportTaskPlanAndAgentInspectorComposeUi() {
        runBlocking {
        // 1. Progressive SKILL.md trigger matching
        val matched = skillRegistry.selectRelevantSkills(
            prompt = "Diagnose gradle build aapt2 error in Android project",
            workspaceFileNames = listOf("build.gradle.kts", "gradle/libs.versions.toml"),
        )
        assertTrue(matched.any { it.metadata.id == "gradle-sdk-doctor" })

        // 2. Import custom SKILL.md from mock GitHub raw endpoint
        val port = startMockHttpServer {
            Triple(
                200,
                "text/markdown",
                """
                ---
                id: rust-cargo-check
                title: Rust & Cargo Verifier
                description: Cargo clippy and test verifier skill
                triggers: rust, cargo, clippy
                ---

                # Rust Mastery
                Always run `cargo test` and `cargo clippy` after patching `.rs` files.
                """.trimIndent(),
            )
        }
        val imported = skillRegistry.importSkillFromGitHubUrl(
            "http://127.0.0.1:$port/skills/rust-cargo-check/SKILL.md",
            browserSubsystem,
        ).getOrThrow()
        assertEquals("rust-cargo-check", imported.id)
        assertTrue(imported.isCustomImported)

        // 3. Autonomous agent prepareAgentContext + post-edit review pass updates TaskPlan
        val prep = autonomousAgent.prepareAgentContext(
            prompt = "Implement responsive Rust dashboard and fix gradle build",
            role = ChatRole.CODER,
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = "ai-workspace",
            sessionId = "sess_ui_test",
        )
        assertEquals(WorkflowApproach.FULL_METHODOLOGY, prep.workflow)
        assertTrue(prep.enrichedInstruction.contains("Superpowers + BMad"))

        storage.writeFile(EnvironmentScope.USER_FACING, "ai-workspace", "hello.txt", "verified\n")
        spring.startOrUpdateTask("task_ui", "proj", "ai-workspace", EnvironmentScope.USER_FACING, "test", "step1", SpringPhase.EXECUTING)
        spring.recordModifiedFile("task_ui", "hello.txt")
        val reviewNotes = autonomousAgent.runPostEditVerificationPass("task_ui", "Test fix", EnvironmentScope.USER_FACING, "ai-workspace")
        assertTrue(reviewNotes.any { it.contains("Verified 1 modified file(s)") })
        assertTrue(taskPlanManager.activePlan.value?.items?.all { it.status == PlanChecklistStatus.DONE } == true)

        // 4. Mount AgentInspectorBottomSheet Compose UI and verify key sections
        val state = AgentInspectorState(
            activePlan = TaskPlan(
                planId = "p1",
                goalSummary = "Fix Gradle & Verify Localhost",
                workflowApproach = WorkflowApproach.FULL_METHODOLOGY,
                items = listOf(PlanTaskItem("1", "Inspect AGP matrix", PlanChecklistStatus.DONE)),
            ),
            loadedSkills = listOf(imported),
            allAvailableSkillsCount = skillRegistry.catalog.value.size,
            memoryHits = memoryEngine.recentHits.value,
            graphHits = memoryEngine.recentGraphEdges.value,
            browserSnapshot = BrowserVerifySnapshot("http://127.0.0.1:8080/", title = "Live App", httpCode = 200, visibleTextPreview = "OK", domReady = true),
            buildDoctorReport = BuildDoctorReport(jdkInfo = "JDK 17", agpVersion = "8.9.1", gradleWrapperVersion = "8.11.1", ready = true),
            reviewNotes = reviewNotes,
        )

        composeTestRule.setContent {
            VsUltraTheme {
                AgentInspectorBottomSheet(
                    inspectorState = state,
                    availableSkills = skillRegistry.catalog.value,
                    recentSteps = listOf(AgentExecutionStep("s1", 1, "apply_exact_patch", "USER_FACING:ai-workspace", "Patched")),
                    pendingConfirmation = null,
                    onDismiss = {},
                    onRunBuildDoctor = {},
                    onVerifyBrowser = {},
                    onLoadSkill = {},
                    onImportSkillUrl = {},
                    onQueryMemory = {},
                    onStopBackgroundProcess = {},
                    onApproveConfirmation = {},
                    onDenyConfirmation = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("agent_inspector_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_plan_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Fix Gradle & Verify Localhost", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_doctor_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_browser_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_skills_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_memory_section").performScrollTo().assertIsDisplayed()
        }
    }
}
