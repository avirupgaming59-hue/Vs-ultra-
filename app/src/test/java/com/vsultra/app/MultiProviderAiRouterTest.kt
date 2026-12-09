package com.vsultra.app

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.vsultra.app.core.ai.AiOrchestratorRouter
import com.vsultra.app.core.ai.AiWorkspaceTools
import com.vsultra.app.core.ai.CodingPlaybookProvider
import com.vsultra.app.core.ai.ModelCapabilityAnalyzer
import com.vsultra.app.core.ai.ModelDiscoveryManager
import com.vsultra.app.core.ai.ProviderConfigStore
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AiDiscoveryStatus
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.AnalyzedModelProfile
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.DiscoveredAiModel
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.ModelPricingTier
import com.vsultra.app.domain.ModelStrengthCategory
import com.vsultra.app.domain.ProviderApiType
import com.vsultra.app.domain.ProviderConfig
import com.vsultra.app.domain.ProviderSlotId
import com.vsultra.app.ui.components.MultiProviderSettingsCard
import com.vsultra.app.ui.theme.VsUltraTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiProviderAiRouterTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var storage: InternalStorageManager
    private lateinit var runtimeManager: RuntimeManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "internal").deleteRecursively()
        File(context.filesDir, "workspaces").deleteRecursively()
        context.getSharedPreferences("vsultra_provider_configs_test", Context.MODE_PRIVATE).edit().clear().commit()
        storage = InternalStorageManager(context)
        runtimeManager = RuntimeManager(context, storage)
    }

    @After
    fun tearDown() {
        runtimeManager.shutdownAll()
    }

    @Test
    fun `provider store discovery analyzer playbook and failover routing work end to end`() = runBlocking {
        // Mock Provider 1 (Gemini-Compatible) & Provider 2 (OpenAI-Compatible)
        val server = ServerSocket(0, 12, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val baseUrl = "http://127.0.0.1:$port"

        val thread = thread {
            // Expect requests:
            // 1. GET /v1beta/models?key=AQ.test-token
            // 2. GET /v1/models (OpenAI provider)
            // 3. POST /v1beta/models/gemini-2.5-pro:generateContent (live probe)
            // 4. POST /v1/chat/completions (live probe for coder)
            // 5. POST /v1/chat/completions (live probe for mini)
            // 6. POST /v1beta/models/gemini-2.5-pro:generateContent -> 429 rate limit during routing!
            // 7. POST /v1/chat/completions -> 200 failover reply from Provider 2!
            repeat(7) {
                server.accept().use { sock ->
                    val input = sock.getInputStream()
                    val headerLines = mutableListOf<String>()
                    val lineBytes = java.io.ByteArrayOutputStream()
                    var prev = -1
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        if (b == '\n'.code) {
                            val rawLine = lineBytes.toByteArray().toString(Charsets.UTF_8)
                                .trimEnd('\r')
                            lineBytes.reset()
                            if (rawLine.isEmpty()) break
                            headerLines += rawLine
                        } else {
                            lineBytes.write(b)
                        }
                        prev = b
                    }
                    val requestLine = headerLines.firstOrNull().orEmpty()
                    val contentLen = headerLines
                        .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    val reqBody = if (contentLen > 0) {
                        val buf = ByteArray(contentLen)
                        var read = 0
                        while (read < contentLen) {
                            val r = input.read(buf, read, contentLen - read)
                            if (r <= 0) break
                            read += r
                        }
                        String(buf, 0, read, Charsets.UTF_8)
                    } else ""

                    val (status, respBody) = when {
                        requestLine.contains("GET /v1beta/models") -> {
                            "200 OK" to """
                            {
                              "models": [
                                {
                                  "name": "models/gemini-2.5-pro",
                                  "inputTokenLimit": 1048576,
                                  "outputTokenLimit": 65536,
                                  "supportedGenerationMethods": ["generateContent"]
                                }
                              ]
                            }
                            """.trimIndent()
                        }
                        requestLine.contains("GET /v1/models") -> {
                            "200 OK" to """
                            {
                              "data": [
                                {
                                  "id": "qwen-coder-32b",
                                  "owned_by": "pool",
                                  "context_window": 131072,
                                  "pricing": {"prompt": "0.0005", "completion": "0.001"},
                                  "modalities": ["text", "code", "tool_calling"]
                                },
                                {
                                  "id": "fast-mini-free:free",
                                  "owned_by": "pool",
                                  "context_window": 65536,
                                  "pricing": {"prompt": "0", "completion": "0"},
                                  "modalities": ["text", "code"]
                                }
                              ]
                            }
                            """.trimIndent()
                        }
                        requestLine.contains("generateContent") && reqBody.contains("Reply with compact JSON only") -> {
                            "200 OK" to """
                            {
                              "candidates": [
                                {"content": {"parts": [{"text": "{\"status\":\"ok\",\"code\":\"fun sum(a:Int,b:Int)=a+b\"}"}]}}
                              ]
                            }
                            """.trimIndent()
                        }
                        requestLine.contains("/v1/chat/completions") && reqBody.contains("Reply with compact JSON only") -> {
                            "200 OK" to """
                            {
                              "choices": [
                                {"message": {"role": "assistant", "content": "{\"status\":\"ok\",\"code\":\"fun sum(a:Int,b:Int)=a+b\"}"}}
                              ]
                            }
                            """.trimIndent()
                        }
                        requestLine.contains("generateContent") -> {
                            // Simulate HTTP 429 rate-limit during primary coding call to test failover
                            "429 Too Many Requests" to """{"error":{"message":"Rate limit exceeded"}}"""
                        }
                        else -> {
                            // Failover provider 2 handles it cleanly
                            "200 OK" to """
                            {
                              "choices": [
                                {"message": {"role": "assistant", "content": "Root cause identified via failover coder model."}}
                              ]
                            }
                            """.trimIndent()
                        }
                    }

                    val bodyBytes = respBody.toByteArray(Charsets.UTF_8)
                    val header = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
                    sock.getOutputStream().write(bodyBytes)
                    sock.getOutputStream().flush()
                }
            }
        }

        try {
            val store = ProviderConfigStore(context)
            store.saveProvider(
                ProviderConfig(
                    slot = ProviderSlotId.PROVIDER_1,
                    providerName = "Provider 1 AQ",
                    baseUrl = baseUrl,
                    apiKey = "AQ.test-token",
                    apiType = ProviderApiType.GEMINI_COMPATIBLE,
                    enabled = true,
                ),
            )
            store.saveProvider(
                ProviderConfig(
                    slot = ProviderSlotId.PROVIDER_2,
                    providerName = "Provider 2 Pool",
                    baseUrl = baseUrl,
                    apiKey = "sk-master-pool-test-key",
                    apiType = ProviderApiType.OPENAI_COMPATIBLE,
                    enabled = true,
                ),
            )
            assertEquals(2, store.getEnabledConfiguredProviders().size)

            val discovery = ModelDiscoveryManager(storage)
            val analyzer = ModelCapabilityAnalyzer(storage)
            val playbook = CodingPlaybookProvider(context)
            val router = AiOrchestratorRouter(store, discovery, analyzer, playbook)

            val analyzed = router.discoverAndAnalyzeAll(runLiveProbes = true)
            assertEquals(3, analyzed.size)
            assertTrue(discovery.catalogFile.exists())
            assertTrue(analyzer.knowledgeBaseFile.exists())

            val loadedCatalog = discovery.loadCachedCatalog()
            assertEquals(3, loadedCatalog.size)
            assertTrue(loadedCatalog.any { it.id == "fast-mini-free:free" && it.pricing == ModelPricingTier.FREE })
            assertTrue(loadedCatalog.any { it.id == "qwen-coder-32b" && it.pricing == ModelPricingTier.PREMIUM })
            assertTrue(loadedCatalog.any { it.id == "gemini-2.5-pro" && it.inputTokenLimit == 1048576 })

            val kbPrompt = router.buildEnrichedSystemInstruction("Base prompt", ChatRole.ARCHITECT)
            assertTrue(kbPrompt.contains("tcg,thread=multi"))
            assertTrue(kbPrompt.contains("code-server --auth none"))
            assertTrue(kbPrompt.contains("qwen-coder-32b"))

            // Verify Fix with AI routes to FREE fast model first
            val fixQueue = router.buildCandidateQueue(
                prompt = "Fix with AI: EADDRINUSE port 8080",
                role = ChatRole.DEBUGGER,
                mode = AiExecutionMode.STANDARD,
            )
            assertEquals("fast-mini-free:free", fixQueue.first().model.id)

            // Verify heavy architecture routing picks COMPLEX_CODING and fails over cleanly from 429 on Provider 1
            val spring = SpringRecoveryEngine(storage)
            val tools = AiWorkspaceTools(storage, runtimeManager, spring)
            val routed = router.executeWithFailover(
                prompt = "Design multi-file architecture refactor for VM engine",
                role = ChatRole.ARCHITECT,
                mode = AiExecutionMode.MAX,
                systemInstruction = kbPrompt,
                history = emptyList(),
                tools = tools,
                toolDeclarations = emptyList(),
                scope = EnvironmentScope.USER_FACING,
                workspaceSlugOrProjectId = "ai-workspace",
                taskId = "task_router_test",
            )
            assertTrue(routed.isSuccess)
            val reply = routed.getOrThrow()
            assertEquals(ProviderSlotId.PROVIDER_2, reply.decision.selectedProviderSlot)
            assertEquals("qwen-coder-32b", reply.decision.selectedModelId)
            assertTrue(reply.decision.failoverAttempts.any { it.contains("429") })
            assertTrue(reply.text.contains("failover coder model"))
        } finally {
            server.close()
            thread.join(2000)
        }
    }

    @Test
    fun `multi-provider settings card renders all 3 slots discovery trigger and free vs premium models`() {
        val sampleProviders = listOf(
            ProviderConfig(ProviderSlotId.PROVIDER_1, "AQ Provider", "https://api.p1.example", "AQ.abc", ProviderApiType.GEMINI_COMPATIBLE, true),
            ProviderConfig(ProviderSlotId.PROVIDER_2, "Pool Provider", "https://api.p2.example", "sk-master-pool-abc", ProviderApiType.OPENAI_COMPATIBLE, true),
            ProviderConfig(ProviderSlotId.PROVIDER_3, "XT Provider", "", "", ProviderApiType.OPENAI_COMPATIBLE, true),
        )
        val sampleModels = listOf(
            AnalyzedModelProfile(
                model = DiscoveredAiModel(
                    id = "llama-free-fast",
                    providerSlot = ProviderSlotId.PROVIDER_2,
                    providerName = "Pool Provider",
                    apiType = ProviderApiType.OPENAI_COMPATIBLE,
                    pricing = ModelPricingTier.FREE,
                ),
                strength = ModelStrengthCategory.TERMINAL_ERROR_FIX,
                latencyMs = 210L,
            ),
            AnalyzedModelProfile(
                model = DiscoveredAiModel(
                    id = "claude-architect-pro",
                    providerSlot = ProviderSlotId.PROVIDER_3,
                    providerName = "XT Provider",
                    apiType = ProviderApiType.OPENAI_COMPATIBLE,
                    pricing = ModelPricingTier.PREMIUM,
                ),
                strength = ModelStrengthCategory.COMPLEX_CODING,
                latencyMs = 890L,
            ),
        )

        var discoverTapped = false
        composeTestRule.setContent {
            VsUltraTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MultiProviderSettingsCard(
                        providers = sampleProviders,
                        analyzedModels = sampleModels,
                        discoveryStatus = AiDiscoveryStatus(summaryText = "Ready: 2 models"),
                        selectedModelId = "auto-router",
                        onSaveProvider = {},
                        onDiscoverAndAnalyze = { discoverTapped = true },
                        onRefreshModelsOnly = {},
                        onSelectModelId = {},
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("multi_provider_settings_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("provider_slot_provider_1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("provider_slot_provider_2").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("provider_slot_provider_3").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("discover_analyze_models_button").performScrollTo().performClick()
        assertTrue(discoverTapped)
        composeTestRule.onNodeWithText("Free Models (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Premium Models (1)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("analyzed_model_llama-free-fast").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("analyzed_model_claude-architect-pro").performScrollTo().assertIsDisplayed()
    }
}
