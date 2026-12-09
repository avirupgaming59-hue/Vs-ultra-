package com.vsultra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.agent.AgentBrowserSubsystem
import com.vsultra.app.core.agent.AndroidBuildDoctor
import com.vsultra.app.core.agent.AutonomousCodingAgent
import com.vsultra.app.core.agent.BackgroundProcessManager
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.agent.TaskPlanManager
import com.vsultra.app.core.ai.AiAgentEngine
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.ToolExecutionOutcome
import com.vsultra.app.core.firebase.FirestoreSyncRepository
import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.core.knowledge.GitHubRepoCrawler
import com.vsultra.app.core.knowledge.LanguageAndSecurityAuditor
import com.vsultra.app.core.knowledge.RepoKnowledgeDistiller
import com.vsultra.app.core.knowledge.UnifiedBrainStore
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.BrainSyncStatus
import com.vsultra.app.domain.CodeAuditReport
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoKnowledgeCategory
import com.vsultra.app.ui.screens.KnowledgeHubScreen
import com.vsultra.app.ui.theme.VsUltraTheme
import com.vsultra.app.viewmodel.VsUltraViewModel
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
class GitHubKnowledgeEngineTest {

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
    private lateinit var brainStore: UnifiedBrainStore
    private lateinit var auditor: LanguageAndSecurityAuditor
    private lateinit var distiller: RepoKnowledgeDistiller
    private lateinit var knowledgeEngine: GitHubKnowledgeEngine
    private lateinit var tools: AiWorkspaceTools
    private lateinit var aiEngine: AiAgentEngine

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
        brainStore = UnifiedBrainStore(context, storage, skillRegistry, memoryEngine)
        auditor = LanguageAndSecurityAuditor(brainStore, storage)
        distiller = RepoKnowledgeDistiller(brainStore)
        val crawler = GitHubRepoCrawler()
        knowledgeEngine = GitHubKnowledgeEngine(brainStore, crawler, distiller, auditor, storage)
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
            knowledgeEngine = knowledgeEngine,
        )
        val autonomousAgent = AutonomousCodingAgent(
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
        aiEngine = AiAgentEngine(
            tools = tools,
            autonomousAgent = autonomousAgent,
            knowledgeEngine = knowledgeEngine,
        )
    }

    @After
    fun tearDown() {
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        backgroundProcessManager.stopAll()
        runtime.shutdownAll()
    }

    private data class MockHttpResponse(
        val code: Int,
        val contentType: String,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private fun startMockGitHubServer(
        handler: (path: String, requestHeaders: Map<String, String>) -> MockHttpResponse,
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
                        val reqHeaders = linkedMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                reqHeaders[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        val resp = handler(path, reqHeaders)
                        val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
                        val statusText = when (resp.code) {
                            200 -> "OK"
                            304 -> "Not Modified"
                            404 -> "Not Found"
                            else -> "Error"
                        }
                        val extraHeaders = resp.headers.entries.joinToString("") { (k, v) -> "$k: $v\r\n" }
                        val headerBytes = (
                            "HTTP/1.1 ${resp.code} $statusText\r\n" +
                                "Content-Type: ${resp.contentType}; charset=utf-8\r\n" +
                                "Content-Length: ${bodyBytes.size}\r\n" +
                                extraHeaders +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8)
                        sock.getOutputStream().apply {
                            write(headerBytes)
                            if (resp.code != 304) write(bodyBytes)
                            flush()
                        }
                    }
                }
            }
        }
        return serverSocket.localPort
    }

    @Test
    fun test01_seed67ReposAnd13LanguagesAndBundledSkillsLoaded() = runBlocking {
        knowledgeEngine.initialize()

        val repos = brainStore.repos.value
        assertEquals("Expected all 67 unique deduplicated seed repositories", 67, repos.size)
        assertEquals("Zero duplicate seed repository URLs allowed", 67, repos.map { it.url.lowercase() }.distinct().size)
        RepoKnowledgeCategory.entries.forEach { cat ->
            assertTrue("Expected category $cat to be populated", repos.any { it.category == cat })
        }

        val languages = brainStore.languages.value
        assertEquals("Expected all 13 language profiles", 13, languages.size)
        val expectedLangIds = setOf(
            "c", "cpp", "rust", "go", "java", "kotlin", "python",
            "javascript", "typescript", "csharp", "php", "ruby", "swift",
        )
        assertEquals(expectedLangIds, languages.map { it.id }.toSet())

        val skillIds = skillRegistry.catalog.value.map { it.id }.toSet()
        assertTrue(skillIds.contains("ui-ux-pro-max"))
        assertTrue(skillIds.contains("cloudflare-security-audit"))
        assertTrue(skillIds.contains("codeql-owasp-audit"))
        assertTrue(skillIds.contains("python-mypy-black-sqlalchemy"))
        assertTrue(skillIds.contains("polyglot-language-selector"))
        assertTrue(brainStore.auditRules.value.size >= 10)
        assertTrue(brainStore.getCurrentParityHash().isNotBlank())
    }

    @Test
    fun test02_onlineAndOfflineAi_identicalLanguageChoiceAndSecurityAuditAndKnowledgeParity() = runBlocking {
        knowledgeEngine.initialize()

        // 1. Seed a workspace with real insecure & anti-pattern lines across Python, Kotlin, JS + a clean file
        val slug = "security-audit-ws"
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            slug,
            "api/server.py",
            """
            import sqlite3
            API_TOKEN = "ghp_ExampleLeakToken1234567890"
            def get_user(conn, user_id):
                return conn.execute("SELECT * FROM users WHERE id = " + user_id)
            def load_items(items=[]):
                try:
                    return items
                except:
                    return []
            """.trimIndent(),
        )
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            slug,
            "app/MainScreen.kt",
            """
            import kotlinx.coroutines.GlobalScope
            fun unsafeHelper(name: String?): Int {
                GlobalScope.launch { }
                return name!!.length
            }
            """.trimIndent(),
        )

        // 2. Compare Online AI tool / prompt block vs Offline AI deterministic reply on Language Philosophy
        val langQuery = "Why was Rust created vs Go and when should I choose each?"
        val offlineLangReply = aiEngine.offlineDeterministicReply(
            prompt = langQuery,
            workspaceSlugOrProjectId = slug,
            scope = EnvironmentScope.USER_FACING,
        )
        val onlineToolLang = tools.invokeTool(
            taskId = "online_1",
            stepIndex = 1,
            toolName = "language_advisor",
            args = JSONObject().put("query", langQuery),
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = slug,
            executionMode = AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed

        assertEquals(onlineToolLang.output, offlineLangReply)
        val parityHash = brainStore.getCurrentParityHash()
        assertTrue(offlineLangReply.contains(parityHash))
        assertTrue(offlineLangReply.contains("Rust"))
        assertTrue(offlineLangReply.contains("Go"))
        assertTrue(offlineLangReply.contains("Graydon Hoare"))
        assertTrue(offlineLangReply.contains("borrow-checker"))

        val sharedPromptBlock = knowledgeEngine.buildSharedBrainPromptBlock(
            query = langQuery,
            workspaceFileNames = tools.listFilePaths(EnvironmentScope.USER_FACING, slug),
        )
        assertTrue(sharedPromptBlock.contains("Parity: $parityHash"))
        assertTrue(sharedPromptBlock.contains("Rust"))

        // 3. Compare Online vs Offline 5-phase Security & Language Audit
        val offlineAudit = aiEngine.offlineDeterministicReply(
            prompt = "Run security audit on workspace",
            workspaceSlugOrProjectId = slug,
            scope = EnvironmentScope.USER_FACING,
        )
        val onlineAudit = tools.invokeTool(
            taskId = "online_2",
            stepIndex = 2,
            toolName = "security_audit_workspace",
            args = JSONObject(),
            scope = EnvironmentScope.USER_FACING,
            workspaceSlugOrProjectId = slug,
            executionMode = AiExecutionMode.STANDARD,
        ) as ToolExecutionOutcome.Executed

        // Strip timestamps only implicitly (toMarkdown() doesn't include timestamps)
        assertEquals(onlineAudit.output, offlineAudit)
        assertTrue(offlineAudit.contains("api/server.py:2"))
        assertTrue(offlineAudit.contains("api/server.py:4"))
        assertTrue(offlineAudit.contains("app/MainScreen.kt:3"))
        assertTrue(offlineAudit.contains("app/MainScreen.kt:4"))
        assertTrue(offlineAudit.contains("CWE-798"))
        assertTrue(offlineAudit.contains("CWE-89"))

        // 4. Verify zero false positives on clean code
        val cleanSlug = "clean-ws"
        storage.writeFile(
            EnvironmentScope.USER_FACING,
            cleanSlug,
            "clean.py",
            """
            import os
            def get_api_key() -> str:
                return os.environ.get("SERVICE_KEY", "")
            """.trimIndent(),
        )
        val cleanReport = knowledgeEngine.runSecurityAndLanguageAudit(EnvironmentScope.USER_FACING, cleanSlug)
        assertEquals(0, cleanReport.findings.size)
    }

    @Test
    fun test03_liveGitHubCrawlerDistillerAnd304EtagCache() = runBlocking {
        knowledgeEngine.initialize()
        val initialHash = brainStore.getCurrentParityHash()
        var sawIfNoneMatch = false
        var mockPort = 0

        mockPort = startMockGitHubServer { path, reqHeaders ->
            when {
                path == "/repos/acme/awesome-polyglot" -> {
                    val etagSent = reqHeaders["if-none-match"].orEmpty()
                    if (etagSent == "\"etag-v1\"") {
                        sawIfNoneMatch = true
                        MockHttpResponse(304, "application/json", "", mapOf("ETag" to "\"etag-v1\""))
                    } else {
                        val body = JSONObject()
                            .put("stargazers_count", 4200)
                            .put("default_branch", "main")
                            .put("description", "Polyglot systems & UI skill pack")
                            .put("topics", JSONArray().put("rust").put("ui-ux").put("security"))
                            .toString()
                        MockHttpResponse(200, "application/json", body, mapOf("ETag" to "\"etag-v1\"", "X-RateLimit-Remaining" to "59"))
                    }
                }
                path == "/repos/acme/awesome-polyglot/git/trees/main?recursive=1" -> {
                    val tree = JSONArray()
                        .put(JSONObject().put("path", "README.md").put("type", "blob"))
                        .put(JSONObject().put("path", "skills/polyglot-ci/SKILL.md").put("type", "blob"))
                    MockHttpResponse(200, "application/json", JSONObject().put("tree", tree).toString())
                }
                path == "/acme/awesome-polyglot/main/README.md" -> {
                    MockHttpResponse(
                        200,
                        "text/markdown",
                        """
                        # Awesome Polyglot Pack
                        - Use strict linters and parameterized queries.
                        - Also integrates https://github.com/obra/superpowers
                        """.trimIndent(),
                    )
                }
                path == "/acme/awesome-polyglot/main/skills/polyglot-ci/SKILL.md" -> {
                    MockHttpResponse(
                        200,
                        "text/markdown",
                        """
                        ---
                        id: custom-polyglot-ci
                        title: Custom Polyglot CI Skill
                        description: Automated polyglot CI verification skill
                        triggers: ci, polyglot, pipeline
                        ---

                        # Polyglot CI Rules
                        1. Run static analysis on every commit.
                        """.trimIndent(),
                    )
                }
                else -> MockHttpResponse(404, "text/plain", "Not found")
            }
        }

        val liveCrawler = GitHubRepoCrawler(
            apiBaseUrl = "http://127.0.0.1:$mockPort",
            rawBaseUrl = "http://127.0.0.1:$mockPort",
        )
        val liveEngine = GitHubKnowledgeEngine(brainStore, liveCrawler, distiller, auditor, storage)

        val firstIngest = liveEngine.ingestCustomRepository("https://github.com/acme/awesome-polyglot").getOrThrow()
        assertEquals(RepoIngestionState.SYNCED_LIVE, firstIngest.state)
        assertEquals(4200, firstIngest.stars)
        assertEquals("\"etag-v1\"", firstIngest.etag)
        assertEquals(2, firstIngest.discoveredUpstreamSkills) // 1 SKILL.md + 1 linked upstream repo
        assertTrue(skillRegistry.catalog.value.any { it.id == "repo_acme_awesome-polyglot_0" && it.title.contains("Custom Polyglot CI Skill") })
        assertTrue(brainStore.patterns.value.any { it.sourceRepo == "acme/awesome-polyglot" })
        assertTrue(memoryEngine.queryRelatedGraph("awesome-polyglot", limit = 5).isNotEmpty())
        assertFalse("Parity hash must update after learning a new repo", initialHash == brainStore.getCurrentParityHash())

        // Second ingest should hit HTTP 304 Not Modified via ETag
        val secondIngest = liveEngine.ingestCustomRepository("acme/awesome-polyglot").getOrThrow()
        assertTrue(sawIfNoneMatch)
        assertEquals(RepoIngestionState.CACHED_NOT_MODIFIED, secondIngest.state)
    }

    @Test
    fun test04_knowledgeHubComposeUi_displaysSyncedParityBadgeLanguagesAndAuditRunner() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = VsUltraViewModel(app, FirestoreSyncRepository.safeCreate(app))
        runBlocking {
            viewModel.githubKnowledgeEngine.initialize()
            val slug = viewModel.activeProfile().workspaceSlug
            storage.writeFile(
                EnvironmentScope.USER_FACING,
                slug,
                "leak.py",
                "SECRET = \"sk-test-12345678901234567890\"\n",
            )
            viewModel.runWorkspaceSecurityAudit()
        }

        composeTestRule.setContent {
            VsUltraTheme {
                val repos = viewModel.seedRepos.collectAsStateWithLifecycle().value
                val langs = viewModel.languageProfiles.collectAsStateWithLifecycle().value
                val patterns = viewModel.repoPatterns.collectAsStateWithLifecycle().value
                val skills = viewModel.availableSkills.collectAsStateWithLifecycle().value
                val status = viewModel.brainSyncStatus.collectAsStateWithLifecycle().value
                val audit = viewModel.latestAuditReport.collectAsStateWithLifecycle().value
                KnowledgeHubScreen(
                    viewModel = viewModel,
                    repos = repos,
                    languages = langs,
                    patterns = patterns,
                    skills = skills,
                    syncStatus = status,
                    latestAudit = audit,
                    onBack = {},
                    onAskAiPrompt = {},
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            viewModel.latestAuditReport.value != null && viewModel.seedRepos.value.isNotEmpty()
        }

        composeTestRule.onNodeWithTag("brain_sync_parity_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("Online & Offline AI Synced", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("knowledge_hub_list").performScrollToNode(hasText("anthropics/skills", substring = true))
        composeTestRule.onNodeWithText("anthropics/skills", substring = true).assertIsDisplayed()

        // Switch to Languages (13) tab
        composeTestRule.onNodeWithTag("knowledge_hub_list").performScrollToIndex(1)
        composeTestRule.onNodeWithTag("knowledge_tab_languages").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("knowledge_hub_list").performScrollToNode(hasTestTag("language_card_c"))
        composeTestRule.onNodeWithTag("language_card_c").assertIsDisplayed()

        // Switch to Security Audit tab and verify findings render
        composeTestRule.onNodeWithTag("knowledge_hub_list").performScrollToIndex(1)
        composeTestRule.onNodeWithTag("knowledge_tab_audit").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("run_security_audit_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("knowledge_hub_list").performScrollToNode(hasText("CWE-798", substring = true))
        composeTestRule.onNodeWithText("CWE-798", substring = true).assertIsDisplayed()
    }
}
