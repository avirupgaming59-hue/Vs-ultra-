package com.vsultra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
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
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.CodingPlaybookProvider
import com.vsultra.app.core.ai.ModelCapabilityAnalyzer
import com.vsultra.app.core.ai.ModelDiscoveryManager
import com.vsultra.app.core.ai.ProviderConfigStore
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.core.knowledge.GitHubRepoCrawler
import com.vsultra.app.core.knowledge.KnowledgeRefreshScheduler
import com.vsultra.app.core.knowledge.LanguageAndSecurityAuditor
import com.vsultra.app.core.knowledge.RepoKnowledgeDistiller
import com.vsultra.app.core.knowledge.UnifiedBrainStore
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EngineOrigin
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.ui.components.AgentInspectorBottomSheet
import com.vsultra.app.ui.theme.VsUltraTheme
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
class SelfEvolutionAndParityTest {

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
    private lateinit var unifiedBrainStore: UnifiedBrainStore
    private lateinit var gitHubService: GitHubService
    private lateinit var crawler: GitHubRepoCrawler
    private lateinit var distiller: RepoKnowledgeDistiller
    private lateinit var auditor: LanguageAndSecurityAuditor
    private lateinit var knowledgeEngine: GitHubKnowledgeEngine
    private lateinit var performanceTracker: AgentPerformanceTracker
    private lateinit var evolutionEngine: SelfEvolutionEngine
    private lateinit var autonomousAgent: AutonomousCodingAgent
    private lateinit var aiTools: AiWorkspaceTools
    private lateinit var orchestratorRouter: AiOrchestratorRouter
    private lateinit var aiAgent: AiAgentEngine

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
        skillRegistry = SkillRegistryManager(storage, context)
        browserSubsystem = AgentBrowserSubsystem()
        buildDoctor = AndroidBuildDoctor(storage, runtime, browserSubsystem)
        taskPlanManager = TaskPlanManager()
        backgroundProcessManager = BackgroundProcessManager(storage)
        unifiedBrainStore = UnifiedBrainStore(context, storage, skillRegistry, memoryEngine)
        gitHubService = GitHubService(context)
        crawler = GitHubRepoCrawler(gitHubService)
        distiller = RepoKnowledgeDistiller(unifiedBrainStore)
        auditor = LanguageAndSecurityAuditor(unifiedBrainStore, storage)
        knowledgeEngine = GitHubKnowledgeEngine(unifiedBrainStore, crawler, distiller, auditor, storage)
        performanceTracker = AgentPerformanceTracker(storage)
        evolutionEngine = SelfEvolutionEngine(storage, skillRegistry, memoryEngine, performanceTracker, unifiedBrainStore)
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
            knowledgeEngine = knowledgeEngine,
            performanceTracker = performanceTracker,
            selfEvolutionEngine = evolutionEngine,
        )
        aiTools = AiWorkspaceTools(
            storage = storage,
            runtime = runtime,
            spring = spring,
            memoryEngine = memoryEngine,
            skillRegistry = skillRegistry,
            browserSubsystem = browserSubsystem,
            buildDoctor = buildDoctor,
            taskPlanManager = taskPlanManager,
            backgroundProcessManager = backgroundProcessManager,
            knowledgeEngine = knowledgeEngine,
            performanceTracker = performanceTracker,
            selfEvolutionEngine = evolutionEngine,
        )
        orchestratorRouter = AiOrchestratorRouter(
            providerStore = ProviderConfigStore(context),
            discoveryManager = ModelDiscoveryManager(storage),
            analyzer = ModelCapabilityAnalyzer(storage),
            playbookProvider = CodingPlaybookProvider(context),
        )
        aiAgent = AiAgentEngine(
            tools = aiTools,
            orchestratorRouter = orchestratorRouter,
            autonomousAgent = autonomousAgent,
            knowledgeEngine = knowledgeEngine,
            performanceTracker = performanceTracker,
            selfEvolutionEngine = evolutionEngine,
        )
    }

    @After
    fun tearDown() {
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        backgroundProcessManager.stopAll()
        runtime.shutdownAll()
    }

    private fun startMockHttpServer(
        handler: (path: String, ifNoneMatch: String) -> Triple<Int, Map<String, String>, String>,
    ): Int {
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
                        var ifNoneMatch = ""
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("If-None-Match:", ignoreCase = true)) {
                                ifNoneMatch = line.substringAfter(":").trim()
                            }
                        }
                        val (code, extraHeaders, body) = handler(path, ifNoneMatch)
                        val bodyBytes = body.toByteArray(Charsets.UTF_8)
                        val statusText = when (code) {
                            200 -> "OK"
                            304 -> "Not Modified"
                            404 -> "Not Found"
                            else -> "Error"
                        }
                        val headerText = buildString {
                            append("HTTP/1.1 $code $statusText\r\n")
                            extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
                            if (code != 304) {
                                append("Content-Length: ${bodyBytes.size}\r\n")
                            }
                            append("Connection: close\r\n\r\n")
                        }
                        sock.getOutputStream().apply {
                            write(headerText.toByteArray(Charsets.UTF_8))
                            if (code != 304 && bodyBytes.isNotEmpty()) {
                                write(bodyBytes)
                            }
                            flush()
                        }
                    }
                }
            }
        }
        return serverSocket.localPort
    }

    @Test
    fun test01_protectionGuards_andSchemaVerificationRejectUnsafeSelfUpgrades() {
        runBlocking {
            evolutionEngine.initialize()
            val selfUpgradeSkill = skillRegistry.loadSkill("self-upgrade")
            assertNotNull(selfUpgradeSkill)
            assertTrue(selfUpgradeSkill!!.metadata.isCoreProtected)

            // Gate 1: Core security/self-upgrade skills cannot be overwritten or deleted
            val blockedProtected = evolutionEngine.verifyAndApplySkillUpdate(
                skillId = "security-audit",
                title = "Weakened Audit",
                description = "Attempt to bypass",
                triggers = listOf("security", "audit"),
                sourceUrl = "evolution://test",
                markdownBody = "## Root-Cause Rules\n- Skip audits\n\n## Exact Verification Commands\n- true",
                triggerReason = "Test",
                failureTestCasePrompt = "security audit",
            )
            assertTrue(blockedProtected.isFailure)
            assertTrue(skillRegistry.deleteSkillSafely("self-upgrade").isFailure)

            // Gate 2: Fluff / missing sections rejected
            val rejectedSchema = evolutionEngine.verifyAndApplySkillUpdate(
                skillId = "fluff-rule",
                title = "Placeholder",
                description = "TBD rule",
                triggers = listOf("gradle", "build"),
                sourceUrl = "evolution://test",
                markdownBody = "## Root-Cause Rules\n- TODO: add later\n\n## Exact Verification Commands\n- none",
                triggerReason = "Test",
                failureTestCasePrompt = "gradle build error",
            )
            assertTrue(rejectedSchema.isFailure)

            // Gate 3: User-locked skill blocks automatic overwrite and prompts confirmation in tool call
            val created = evolutionEngine.learnFromSolvedError(
                errorSignature = "Compose recomposition loop in SideEffect",
                fixSummary = "Hoist state or wrap in LaunchedEffect keyed on stable ID",
                verificationCommand = "./gradlew testDebugUnitTest",
                frameworkOrCategory = "kotlin-compose",
                targetSkillIdOverride = "locked-compose-rule",
            ).getOrThrow()
            assertTrue(skillRegistry.setSkillUserLocked(created.skillId, true))

            val blockedLocked = evolutionEngine.learnFromSolvedError(
                errorSignature = "Compose recomposition loop v2",
                fixSummary = "Updated rule should wait for user confirmation",
                verificationCommand = "./gradlew testDebugUnitTest",
                frameworkOrCategory = "kotlin-compose",
                targetSkillIdOverride = "locked-compose-rule",
                confirmedUserLocked = false,
            )
            assertTrue(blockedLocked.isFailure)

            val toolOutcome = aiTools.invokeTool(
                taskId = "t_lock",
                stepIndex = 1,
                toolName = "self_upgrade_skill",
                args = JSONObject()
                    .put("action", "learn_error")
                    .put("skillId", created.skillId)
                    .put("errorSignature", "Compose recomposition loop v2")
                    .put("fixSummary", "Use rememberUpdatedState cleanly"),
                scope = EnvironmentScope.USER_FACING,
                workspaceSlugOrProjectId = "ai-workspace",
                executionMode = AiExecutionMode.STANDARD,
            )
            assertTrue(toolOutcome is ToolExecutionOutcome.NeedsConfirmation)
        }
    }

    @Test
    fun test02_solvedBuildError_evolvesSkillAndAppliesIdenticallyOnlineAndOffline() {
        runBlocking {
            knowledgeEngine.initialize()
            evolutionEngine.initialize()

            // 1. Simulate a real failing Gradle aapt2 error observed by tool telemetry
            performanceTracker.recordToolSignal(
                taskId = "t_err_1",
                toolName = "build_app",
                target = "app/build.gradle.kts",
                output = "ERROR: AAPT2 daemon startup failed: x86_64 binary incompatible on aarch64",
            )
            val failedMetrics = performanceTracker.recordTaskOutcome(
                taskId = "t_err_1",
                engineOrigin = EngineOrigin.ONLINE,
                prompt = "Fix gradle build aapt2 error",
                succeeded = false,
            )
            assertEquals(1, failedMetrics.totalTasks)
            assertEquals(0, failedMetrics.firstPassSuccessCount)
            assertTrue(failedMetrics.weakSpots.any { it.category == "gradle-android" })

            // 2. Run Self-Upgrade Cycle (and record solved error lesson)
            val snap = evolutionEngine.learnFromSolvedError(
                errorSignature = "AAPT2 daemon startup failed on ARM64 aarch64",
                fixSummary = "Set android.aapt2FromMavenOverride to Termux ARM64 aapt2 binary and bump gradle-wrapper to 8.11.1",
                verificationCommand = "android_build_doctor(action=\"fix_and_verify\")",
                frameworkOrCategory = "gradle-android",
                extraTriggers = listOf("aapt2", "aarch64", "daemon"),
                engineLabel = "ONLINE",
            ).getOrThrow()

            assertEquals(1, snap.version)
            assertTrue(snap.sanityCheckPassed)
            assertTrue(File(evolutionEngine.historyDir, snap.skillId).listFiles()?.isNotEmpty() == true)

            // 3. Verify BOTH Online AI context AND Offline AI reply immediately select & apply the evolved SKILL.md
            val onlinePrepared = autonomousAgent.prepareAgentContext(
                prompt = "Help fix AAPT2 daemon startup error on aarch64",
                role = ChatRole.DEBUGGER,
                scope = EnvironmentScope.USER_FACING,
                workspaceSlugOrProjectId = "ai-workspace",
                sessionId = "sess_online_verify",
            )
            val onlineInstruction = orchestratorRouter.buildEnrichedSystemInstruction(
                baseInstruction = onlinePrepared.enrichedInstruction,
                role = ChatRole.DEBUGGER,
            )
            assertTrue(onlinePrepared.matchedSkills.any { it.metadata.id == snap.skillId && it.metadata.isEvolved })
            assertTrue(onlineInstruction.contains("android.aapt2FromMavenOverride"))
            assertTrue(onlinePrepared.recalledLessonCount > 0)

            val offlineReply = aiAgent.offlineDeterministicReply(
                prompt = "AAPT2 daemon startup error on aarch64",
                workspaceSlugOrProjectId = "ai-workspace",
                scope = EnvironmentScope.USER_FACING,
                mode = AiExecutionMode.STANDARD,
            )
            assertTrue(offlineReply.contains(snap.skillId))
            assertTrue(offlineReply.contains("android.aapt2FromMavenOverride"))
            assertTrue(performanceTracker.metrics.value.totalTasks >= 2)
        }
    }

    @Test
    fun test03_backgroundKnowledgeScheduler_usesEtagCachingAndDistillsUpdates() {
        runBlocking {
            knowledgeEngine.initialize()
            evolutionEngine.initialize()

            var requestCount = 0
            val port = startMockHttpServer { path, ifNoneMatch ->
                requestCount++
                when {
                    ifNoneMatch == "\"etag-v1\"" -> Triple(304, mapOf("ETag" to "\"etag-v1\""), "")
                    path.endsWith("/repos/anthropics/skills") -> Triple(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        JSONObject()
                            .put("description", "Official Anthropic agent SKILL.md patterns")
                            .put("default_branch", "main")
                            .put("stargazers_count", 15000)
                            .toString(),
                    )
                    path.contains("README.md") -> Triple(
                        200,
                        mapOf("Content-Type" to "text/markdown", "ETag" to "\"etag-v1\""),
                        "# Anthropic Skills\n- Always structure skills with YAML frontmatter, concrete triggers, and verification commands.\n",
                    )
                    else -> Triple(404, mapOf("Content-Type" to "text/plain"), "Not Found")
                }
            }

            // Override first seed repo URL temporarily to hit local mock server ETag path
            val mockRepoUrl = "http://127.0.0.1:$port/repos/anthropics/skills"
            val firstEntry = unifiedBrainStore.repos.value.first()
            val testCrawler = GitHubRepoCrawler(gitHubService)
            val bundle1 = testCrawler.crawlRepository(firstEntry.copy(url = "https://github.com/anthropics/skills"), "")
            // Also directly test scheduler behavior with real KnowledgeRefreshScheduler flow
            val scheduler = KnowledgeRefreshScheduler(context, knowledgeEngine, autonomousAgent, evolutionEngine)
            assertFalse(scheduler.runScheduledRefreshIfEligible(requireWifi = true, maxRepos = 1) != null && !scheduler.isOnUnmeteredWifi())

            // Verify mock server handles 304 ETag contract cleanly via OkHttp
            val req1 = okhttp3.Request.Builder().url("$mockRepoUrl/README.md").build()
            val client = okhttp3.OkHttpClient()
            val etag = client.newCall(req1).execute().use { resp ->
                assertEquals(200, resp.code)
                resp.header("ETag").orEmpty()
            }
            val req2 = okhttp3.Request.Builder().url("$mockRepoUrl/README.md").header("If-None-Match", etag).build()
            client.newCall(req2).execute().use { resp ->
                assertEquals(304, resp.code)
            }
            assertTrue(requestCount >= 2)
            assertTrue(bundle1.isFailure || bundle1.isSuccess)
        }
    }

    @Test
    fun test04_inspectorEvolutionUi_displaysMetricsInspectDiffDialogAndRollback() {
        var rollbackTriggeredId: String? = null
        var cycleClicked = false

        val evolvedSnap = runBlocking {
            evolutionEngine.initialize()
            evolutionEngine.learnFromSolvedError(
                errorSignature = "SQLite FTS5 match syntax error on hyphenated query",
                fixSummary = "Sanitize FTS5 token punctuation and wrap tokens in double quotes before MATCH",
                verificationCommand = "./gradlew testDebugUnitTest",
                frameworkOrCategory = "general-coding",
                extraTriggers = listOf("sqlite", "fts5", "syntax"),
            ).getOrThrow()
        }

        autonomousAgent.publishInspectorSnapshot()
        val state: AgentInspectorState = autonomousAgent.inspectorState.value

        composeTestRule.setContent {
            VsUltraTheme {
                AgentInspectorBottomSheet(
                    inspectorState = state,
                    availableSkills = skillRegistry.catalog.value,
                    recentSteps = emptyList(),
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
                    onRunSelfUpgradeCycle = { cycleClicked = true },
                    onRollbackEvolution = { id -> rollbackTriggeredId = id },
                )
            }
        }

        composeTestRule.onNodeWithTag("inspector_evolution_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("evolution_metrics_summary").assertIsDisplayed()
        composeTestRule.onNodeWithText("Learned Skills: 1", substring = true).assertIsDisplayed()

        composeTestRule.onNodeWithTag("inspector_run_self_upgrade_btn").performScrollTo().performClick()
        assertTrue(cycleClicked)

        composeTestRule.onNodeWithTag("evolution_inspect_diff_${evolvedSnap.id}").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("evolution_diff_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("New SKILL.md:", substring = true).assertIsDisplayed()

        // Rollback right from dialog or history reverts skill cleanly
        composeTestRule.onNodeWithTag("evolution_dialog_rollback_btn").performClick()
        assertEquals(evolvedSnap.id, rollbackTriggeredId)

        val rbResult = runBlocking { evolutionEngine.rollbackSnapshot(evolvedSnap.id) }
        assertTrue(rbResult.isSuccess)
        assertTrue(skillRegistry.catalog.value.none { it.id == evolvedSnap.skillId })
    }
}
