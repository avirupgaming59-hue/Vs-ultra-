package com.vsultra.app.core.ai

import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.vsultra.app.core.agent.AgentPerformanceTracker
import com.vsultra.app.core.agent.AutonomousCodingAgent
import com.vsultra.app.core.agent.SelfEvolutionEngine
import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.ChatMessage
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EngineOrigin
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PendingToolConfirmation
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class ByokProviderConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val modelName: String = "gpt-4o",
)

class AiAgentEngine(
    private val tools: AiWorkspaceTools,
    private val orchestratorRouter: AiOrchestratorRouter? = null,
    private val autonomousAgent: AutonomousCodingAgent? = null,
    private val knowledgeEngine: GitHubKnowledgeEngine? = null,
    private val performanceTracker: AgentPerformanceTracker? = null,
    private val selfEvolutionEngine: SelfEvolutionEngine? = null,
) {
    private val byokClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private data class ToolSpec(
        val name: String,
        val description: String,
        val parameters: Map<String, Schema>,
        val optionalParameters: List<String> = emptyList(),
    )

    private fun buildToolSpecs(): List<ToolSpec> = listOf(
        ToolSpec("inspect_workspace", "Lists files, languages, and sizes in the active workspace.", emptyMap()),
        ToolSpec("index_workspace_symbols", "Builds a symbol index (classes, functions, exports) across workspace files.", emptyMap()),
        ToolSpec(
            "read_file",
            "Reads the text content of a file at relative path.",
            mapOf("path" to Schema.string("Relative file path inside workspace")),
        ),
        ToolSpec(
            "read_file_lines",
            "Reads a specific line range (startLine..endLine) of a file with line numbers.",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "startLine" to Schema.integer("1-based start line"),
                "endLine" to Schema.integer("1-based end line"),
            ),
            optionalParameters = listOf("startLine", "endLine"),
        ),
        ToolSpec(
            "create_file",
            "Creates or overwrites a file with the specified content (auto-saves rollback snapshot).",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "content" to Schema.string("Full file text content"),
            ),
        ),
        ToolSpec(
            "edit_file",
            "Edits an existing file by replacing oldText with newText, or writing content (auto-saves rollback snapshot).",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "oldText" to Schema.string("Exact existing snippet to replace"),
                "newText" to Schema.string("Replacement text"),
            ),
        ),
        ToolSpec(
            "rollback_last_edit",
            "Restores the pre-edit snapshot of a file modified by edit_file or create_file.",
            mapOf("path" to Schema.string("Relative file path to rollback")),
        ),
        ToolSpec(
            "delete_file",
            "Deletes a file or directory (requires user confirmation).",
            mapOf("path" to Schema.string("Relative path to delete")),
        ),
        ToolSpec(
            "mkdir",
            "Creates a directory in the workspace.",
            mapOf("path" to Schema.string("Relative directory path")),
        ),
        ToolSpec(
            "search_project",
            "Searches workspace filenames and text contents for a query string.",
            mapOf("query" to Schema.string("Search keyword or symbol")),
        ),
        ToolSpec(
            "grep_regex",
            "Runs a regex search across all workspace text files with file:line results.",
            mapOf("pattern" to Schema.string("Regular expression pattern")),
        ),
        ToolSpec("inspect_dependencies", "Inspects package.json, requirements.txt, build.gradle.kts, or pom.xml.", emptyMap()),
        ToolSpec(
            "run_terminal",
            "Runs a shell or ws-* command in the workspace (requires confirmation).",
            mapOf("command" to Schema.string("Shell command to execute")),
        ),
        ToolSpec(
            "start_server",
            "Starts the local loopback workspace dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        ToolSpec(
            "launch_localhost_workspace",
            "Allocates a free localhost port, prepares code-server --auth none --bind-addr 127.0.0.1:<port>, starts LocalWorkspaceService, and returns the workbench URL.",
            mapOf(
                "port" to Schema.integer("Preferred local port such as 8080"),
                "wakeLock" to Schema.boolean("Optional CPU wake lock flag"),
            ),
            optionalParameters = listOf("port", "wakeLock"),
        ),
        ToolSpec(
            "stop_server",
            "Stops a running local loopback dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        ToolSpec(
            "restart_server",
            "Restarts a running local loopback dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        ToolSpec("inspect_ports", "Checks active managed ports and Termux code-server port 8080.", emptyMap()),
        ToolSpec(
            "read_logs",
            "Reads recent HTTP logs from the local dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        ToolSpec("run_tests", "Runs workspace test suite or static check.", emptyMap()),
        ToolSpec("build_app", "Runs workspace build command or static verification.", emptyMap()),
        ToolSpec("inspect_errors", "Inspects live WebView JS console errors, terminal stderr, server, and Spring errors.", emptyMap()),
        ToolSpec("diagnose_runtime", "Diagnoses runtime health, Termux availability, and server status.", emptyMap()),
        ToolSpec("restore_context", "Recovers the latest interrupted Spring checkpoint.", emptyMap()),
        ToolSpec(
            "create_checkpoint",
            "Saves a manual Spring context checkpoint.",
            mapOf("summary" to Schema.string("Short checkpoint summary")),
            optionalParameters = listOf("summary"),
        ),
        ToolSpec(
            "http_request",
            "Sends an HTTP request to test a local dev server or REST API endpoint.",
            mapOf(
                "url" to Schema.string("http:// or https:// URL"),
                "method" to Schema.string("GET, POST, PUT, DELETE"),
                "body" to Schema.string("Optional JSON body"),
            ),
            optionalParameters = listOf("method", "body"),
        ),
        ToolSpec(
            "git_ops",
            "Runs Git operations in workspace: status, diff, log, or add_commit.",
            mapOf(
                "action" to Schema.string("status | diff | log | add_commit"),
                "message" to Schema.string("Commit message when action is add_commit"),
            ),
            optionalParameters = listOf("message"),
        ),
        ToolSpec("sync_environments", "Bidirectionally syncs AI Internal workspace with active User Workspace.", emptyMap()),
        ToolSpec(
            "save_agent_memory",
            "Saves persistent project architecture notes or conventions across sessions.",
            mapOf(
                "key" to Schema.string("Memory key"),
                "note" to Schema.string("Architecture fact or rule"),
            ),
        ),
        ToolSpec("read_agent_memory", "Reads persistent project architecture memory saved across sessions.", emptyMap()),
        ToolSpec(
            "glob_files",
            "Matches workspace file paths recursively by glob pattern (e.g. **/*.kt, *.ts).",
            mapOf("pattern" to Schema.string("Glob pattern such as **/*.kt or *.tsx")),
        ),
        ToolSpec(
            "grep_search",
            "Searches workspace source files on disk using a regex pattern and returns file:line matches.",
            mapOf("pattern" to Schema.string("Regex pattern to match")),
        ),
        ToolSpec(
            "read_file_range",
            "Reads an exact line range (startLine..endLine or offset/limit) of a file preserving formatting.",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "startLine" to Schema.integer("1-based start line"),
                "endLine" to Schema.integer("1-based end line"),
            ),
            optionalParameters = listOf("startLine", "endLine"),
        ),
        ToolSpec(
            "apply_exact_patch",
            "Applies a strict byte- & indentation-preserving unique search/replace patch (fails if oldText is missing or ambiguous unless replaceAll=true).",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "oldText" to Schema.string("Unique exact snippet to match"),
                "newText" to Schema.string("Replacement snippet"),
                "replaceAll" to Schema.boolean("Optional replace all occurrences flag"),
            ),
            optionalParameters = listOf("replaceAll"),
        ),
        ToolSpec(
            "pty_shell_exec",
            "Executes a shell command in workspace directory (destructive/mutating commands require approval).",
            mapOf("command" to Schema.string("Shell command to execute")),
        ),
        ToolSpec(
            "background_process_manager",
            "Starts, lists, tails logs, or stops non-blocking background dev processes (Vite, FastAPI, daemons).",
            mapOf(
                "action" to Schema.string("start | list | logs | stop"),
                "command" to Schema.string("Command to run when action=start"),
                "processId" to Schema.string("Process ID when action=logs or stop"),
            ),
            optionalParameters = listOf("command", "processId"),
        ),
        ToolSpec(
            "web_search",
            "Searches official documentation and live web results using DuckDuckGo with optional preferred domain filter.",
            mapOf(
                "query" to Schema.string("Search query"),
                "domain" to Schema.string("Optional domain filter e.g. developer.android.com"),
            ),
            optionalParameters = listOf("domain"),
        ),
        ToolSpec(
            "fetch_docs",
            "Fetches an HTTPS documentation page or localhost page and converts HTML cleanly to Markdown (SSRF-guarded).",
            mapOf("url" to Schema.string("https:// documentation URL")),
        ),
        ToolSpec(
            "browser_use",
            "BrowserAgentController: verifies localhost web apps (HTTP + DOM title/text + JS console errors + error overlays) or clicks/fills UI elements (gated by confirmation).",
            mapOf(
                "action" to Schema.string("verify_localhost | navigate | snapshot | click | fill"),
                "url" to Schema.string("Target http://127.0.0.1:<port> URL or port"),
                "selector" to Schema.string("CSS selector for click/fill"),
                "value" to Schema.string("Input value for fill"),
            ),
            optionalParameters = listOf("url", "selector", "value"),
        ),
        ToolSpec(
            "android_build_doctor",
            "Android & Gradle Build Doctor: inspect JDK/SDK/AGP/Gradle/ARM64 aapt2, lookup docs on errors, apply safe fixes, and run ./gradlew assembleDebug.",
            mapOf(
                "action" to Schema.string("inspect | diagnose_with_docs | fix_and_verify"),
                "errorLog" to Schema.string("Optional build error snippet for live docs lookup"),
            ),
            optionalParameters = listOf("errorLog"),
        ),
        ToolSpec(
            "load_skill",
            "Loads full markdown playbook instructions from a registered coding skill ID (progressive disclosure).",
            mapOf("skillId" to Schema.string("Skill ID such as gradle-sdk-doctor or android-kotlin-compose")),
            optionalParameters = listOf("skillId"),
        ),
        ToolSpec(
            "import_skill",
            "Imports a custom coding SKILL.md directly from a GitHub URL into the local skill registry.",
            mapOf("url" to Schema.string("GitHub or raw URL to SKILL.md")),
        ),
        ToolSpec(
            "task_plan",
            "Creates or updates live Antigravity checklist items ([ ], [/], [x]) visible in the Inspector Drawer.",
            mapOf(
                "action" to Schema.string("create | update_step | complete | status"),
                "goal" to Schema.string("Task goal summary for create"),
                "stepId" to Schema.string("Step ID or 1-based index for update_step"),
                "status" to Schema.string("PENDING | IN_PROGRESS | DONE | SKIPPED"),
                "detail" to Schema.string("Step detail note"),
            ),
            optionalParameters = listOf("goal", "stepId", "status", "detail"),
        ),
        ToolSpec(
            "memory_query",
            "Searches 3-layer persistent SQLite+FTS5 memory (L1 observations, L2 user/project stack prefs, L3 Knowledge Graph).",
            mapOf("query" to Schema.string("Symbol, file, bug, or topic to recall")),
        ),
        ToolSpec(
            "memory_save_graph",
            "Persists L2 project preferences or L3 Knowledge Graph links (bug/file -> verified fix & rationale).",
            mapOf(
                "kind" to Schema.string("graph | preference"),
                "fromNode" to Schema.string("Source file, symbol, or bug"),
                "relation" to Schema.string("FIXED_BY | DEPENDS_ON | USES"),
                "toNode" to Schema.string("Target file, symbol, or fix"),
                "rationale" to Schema.string("Why this decision or fix works"),
                "verifiedFix" to Schema.string("Verified command or patch summary"),
                "key" to Schema.string("Preference key when kind=preference"),
                "value" to Schema.string("Preference value when kind=preference"),
            ),
            optionalParameters = listOf("fromNode", "relation", "toNode", "rationale", "verifiedFix", "key", "value"),
        ),
        ToolSpec(
            "knowledge_query",
            "Queries the Unified GitHub Knowledge Brain (67 seed repos, distilled SKILL.md modules, UI/UX & architecture patterns).",
            mapOf("query" to Schema.string("Topic, library, framework, or security question")),
        ),
        ToolSpec(
            "language_advisor",
            "Explains why programming languages exist, memory/concurrency trade-offs, and recommends the best language for a requirement.",
            mapOf("query" to Schema.string("Problem requirements or languages to compare")),
        ),
        ToolSpec(
            "security_audit_workspace",
            "Runs Cloudflare 5-phase + CodeQL/Semgrep/OWASP + language-specific code audit on workspace files with file:line evidence.",
            mapOf("path" to Schema.string("Optional relative file or directory path")),
            optionalParameters = listOf("path"),
        ),
        ToolSpec(
            "ingest_github_repo",
            "Crawls and distills a GitHub repository URL into UnifiedBrainStore for both Online and Offline AI.",
            mapOf("url" to Schema.string("GitHub repository URL or owner/repo")),
        ),
        ToolSpec(
            "self_upgrade_skill",
            "Synthesizes/updates concrete SKILL.md rules from solved errors, fetched docs, or user corrections with protection & verification gates, or rolls back a snapshot.",
            mapOf(
                "action" to Schema.string("cycle | learn_error | learn_correction | rollback | lock | unlock"),
                "errorSignature" to Schema.string("Concrete solved error signature"),
                "fixSummary" to Schema.string("Verified root-cause fix"),
                "verificationCommand" to Schema.string("Exact command or tool to verify the fix"),
                "skillId" to Schema.string("Optional target skill ID"),
                "snapshotId" to Schema.string("Snapshot ID when action=rollback"),
            ),
            optionalParameters = listOf("errorSignature", "fixSummary", "verificationCommand", "skillId", "snapshotId"),
        ),
        ToolSpec(
            "agent_performance_report",
            "Returns first-pass success rate, retry counts, learned skills count, and recurring weak spots.",
            emptyMap(),
        ),
    )

    private fun buildToolDeclarations(): List<FunctionDeclaration> = buildToolSpecs().map { spec ->
        FunctionDeclaration(
            name = spec.name,
            description = spec.description,
            parameters = spec.parameters,
            optionalParameters = spec.optionalParameters,
        )
    }

    fun streamAssistantReply(
        prompt: String,
        role: ChatRole,
        modelId: String,
        mode: AiExecutionMode,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        workspaceFileListSummary: String,
        history: List<ChatMessage> = emptyList(),
        taskId: String = "task_${System.currentTimeMillis()}",
        byokConfig: ByokProviderConfig = ByokProviderConfig(),
        onStepExecuted: (AgentExecutionStep) -> Unit = {},
        onPendingConfirmation: (PendingToolConfirmation) -> Unit = {},
    ): Flow<String> = flow {
        val capability = ModelCapabilityRegistry.find(modelId)
        val resolvedModelName = if (capability.id == "auto-router") {
            if (role == ChatRole.ARCHITECT || role == ChatRole.DEBUGGER || mode == AiExecutionMode.MAX || prompt.length > 160) {
                "gemini-2.5-pro"
            } else {
                "gemini-2.5-flash"
            }
        } else {
            capability.id
        }

        val preparedContext = runCatching {
            autonomousAgent?.prepareAgentContext(
                prompt = prompt,
                role = role,
                scope = scope,
                workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                sessionId = taskId,
            )
        }.getOrNull()

        val sharedBrainBlock = if (autonomousAgent == null) {
            runCatching {
                knowledgeEngine?.buildSharedBrainPromptBlock(
                    query = prompt,
                    workspaceFileNames = tools.listFilePaths(scope, workspaceSlugOrProjectId),
                ).orEmpty()
            }.getOrDefault("")
        } else {
            ""
        }

        val baseSystemInstruction = """
            You are VS Ultra's Principal Polyglot AI Software Engineer (Antigravity + Claude Code autonomous coding agent), acting as ${role.label} (${role.shortDesc}).
            Execution Mode: ${mode.label}. Target Scope: ${scope.name} ($workspaceSlugOrProjectId). Active Engine: $resolvedModelName.
            Workspace files snapshot:
            $workspaceFileListSummary
            Engineering capabilities across ANY environment (Android/Kotlin, Web/TS/React/Next.js, Node/Express, Python/FastAPI, Rust, Go, C/C++, Docker, SQL, Firebase, Termux Linux):
            1. Explore deeply before editing: call `memory_query`, `knowledge_query`, `language_advisor`, `security_audit_workspace`, `glob_files`, `grep_search`, `read_file_range`, or `web_search`/`fetch_docs`.
            2. Write complete, production-ready, zero-placeholder code. Use `apply_exact_patch` for surgical indentation-preserving edits or `create_file` for new modules (snapshots auto-save for `rollback_last_edit`).
            3. Self-heal autonomously: after writing code in Standard/Autonomous mode, run `run_tests`, `security_audit_workspace`, `android_build_doctor`, `browser_use(action="verify_localhost")`, and `inspect_errors`. Fix any issues before concluding.
            4. Continuously self-upgrade: persist architecture & bug->fix knowledge via `memory_save_graph` and synthesize verified lessons into reusable skills via `self_upgrade_skill` (`assets/skills/self-upgrade/SKILL.md`). Never modify protected safety skills.
            ${KnowledgeDocs.linuxAndTermuxMastery}
            $sharedBrainBlock
            ${preparedContext?.enrichedInstruction.orEmpty()}
            NEVER ask for or output Owner Security Codes, PINs, or private API tokens.
        """.trimIndent()

        val systemInstructionText = orchestratorRouter?.buildEnrichedSystemInstruction(
            baseInstruction = baseSystemInstruction,
            role = role,
            compactPlaybook = capability.id == "custom-byok",
        ) ?: "$baseSystemInstruction\n\n${CodingPlaybookProvider.BUILTIN_PLAYBOOK_MARKDOWN}"

        if (orchestratorRouter != null &&
            (modelId == "auto-router" ||
                orchestratorRouter.analyzer.profiles.value.any { it.model.id == modelId } ||
                orchestratorRouter.discoveryManager.catalog.value.any { it.id == modelId }) &&
            orchestratorRouter.providerStore.getEnabledConfiguredProviders().isNotEmpty()
        ) {
            val routed = orchestratorRouter.executeWithFailover(
                prompt = prompt,
                role = role,
                mode = mode,
                systemInstruction = systemInstructionText,
                history = history,
                tools = tools,
                toolDeclarations = buildToolSpecs().map { it.name to it.description },
                scope = scope,
                workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                taskId = taskId,
                explicitModelId = modelId,
                onStepExecuted = onStepExecuted,
                onPendingConfirmation = { conf ->
                    autonomousAgent?.setPausedForApproval(true)
                    onPendingConfirmation(conf)
                },
                onProgress = { status -> emit(status) },
            )
            if (routed.isSuccess) {
                val reply = routed.getOrThrow()
                val verifyNotes = if (mode != AiExecutionMode.PLAN) {
                    runCatching {
                        autonomousAgent?.runPostEditVerificationPass(
                            taskId = taskId,
                            prompt = prompt,
                            scope = scope,
                            workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                            engineOrigin = EngineOrigin.ONLINE,
                        )
                    }.getOrNull().orEmpty()
                } else {
                    performanceTracker?.recordTaskOutcome(taskId, EngineOrigin.ONLINE, prompt, succeeded = true)
                    emptyList()
                }
                val footer = if (verifyNotes.isNotEmpty()) {
                    "\n\n_Post-edit verification: ${verifyNotes.joinToString(" • ")}_"
                } else ""
                val header = "_Routed to `${reply.decision.selectedModelId}` (${reply.decision.selectedProviderSlot.displayTitle} • ${reply.decision.targetCategory.label} • ${reply.decision.pricingTier.label})_\n\n"
                emit(header + reply.text + footer)
                return@flow
            }
        }

        if (capability.id == "custom-byok") {
            if (byokConfig.baseUrl.isBlank() || byokConfig.apiKey.isBlank()) {
                emit("Custom / Local LLM selected, but API Base URL or Key is not configured yet. Tap the **API / BYOK** button at the top of AI Chat to configure OpenAI, OpenRouter, Ollama, or Termux LLM.")
                return@flow
            }
            try {
                val result = runByokAgentLoop(
                    prompt = prompt,
                    systemInstruction = systemInstructionText,
                    history = history,
                    byokConfig = byokConfig,
                    scope = scope,
                    workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                    mode = mode,
                    taskId = taskId,
                    onStepExecuted = onStepExecuted,
                    onPendingConfirmation = onPendingConfirmation,
                    onProgress = { status -> emit(status) },
                )
                val verifyNotes = if (mode != AiExecutionMode.PLAN) {
                    runCatching {
                        autonomousAgent?.runPostEditVerificationPass(
                            taskId = taskId,
                            prompt = prompt,
                            scope = scope,
                            workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                            engineOrigin = EngineOrigin.ONLINE,
                        )
                    }.getOrNull().orEmpty()
                } else emptyList()
                val footer = if (verifyNotes.isNotEmpty()) {
                    "\n\n_Post-edit verification: ${verifyNotes.joinToString(" • ")}_"
                } else ""
                emit(result + footer)
                return@flow
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit("Custom BYOK error: ${e.localizedMessage ?: "connection failed"}\n\n" +
                    offlineDeterministicReply(prompt, workspaceSlugOrProjectId, scope, mode, taskId, onStepExecuted, onPendingConfirmation))
                return@flow
            }
        }

        if (!capability.isOfflineCapable) {
            try {
                    val toolList = if (capability.supportsToolCalling) {
                        listOf(Tool.functionDeclarations(buildToolDeclarations()))
                    } else {
                        emptyList()
                    }
                    val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                        modelName = resolvedModelName,
                        generationConfig = generationConfig {
                            temperature = 0.25f
                        },
                        tools = toolList,
                        systemInstruction = content { text(systemInstructionText) },
                    )

                    val chatHistory: List<Content> = history
                        .filter { it.content.isNotBlank() && !it.isError }
                        .map { msg ->
                            val r = if (msg.role == "user") "user" else "model"
                            content(role = r) { text(msg.content) }
                        }

                    val chat = model.startChat(history = chatHistory)
                    var stepCounter = 0

                    if (capability.supportsToolCalling) {
                        var response = chat.sendMessage(prompt)
                        val traceLog = StringBuilder()
                        while (response.functionCalls.isNotEmpty() && stepCounter < 25) {
                            val calls = response.functionCalls
                            val responseParts = mutableListOf<FunctionResponsePart>()
                            var pausedForConfirmation = false

                            for (call in calls) {
                                stepCounter++
                                traceLog.append("• `#${stepCounter}` `${call.name}`\n")
                                emit("Agent executing...\n$traceLog")
                                val argsJson = JSONObject()
                                call.args.forEach { (k, v) -> argsJson.put(k, v) }
                                val outcome = tools.invokeTool(
                                    taskId = taskId,
                                    stepIndex = stepCounter,
                                    toolName = call.name,
                                    args = argsJson,
                                    scope = scope,
                                    workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                                    executionMode = mode,
                                )
                                when (outcome) {
                                    is ToolExecutionOutcome.Executed -> {
                                        onStepExecuted(outcome.step)
                                        responseParts += FunctionResponsePart(
                                            call.name,
                                            kotlinx.serialization.json.buildJsonObject {
                                                put("result", kotlinx.serialization.json.JsonPrimitive(outcome.output))
                                            },
                                        )
                                    }
                                    is ToolExecutionOutcome.Blocked -> {
                                        responseParts += FunctionResponsePart(
                                            call.name,
                                            kotlinx.serialization.json.buildJsonObject {
                                                put("blocked", kotlinx.serialization.json.JsonPrimitive(outcome.reason))
                                            },
                                        )
                                    }
                                    is ToolExecutionOutcome.NeedsConfirmation -> {
                                        autonomousAgent?.setPausedForApproval(true)
                                        onPendingConfirmation(outcome.confirmation)
                                        pausedForConfirmation = true
                                        responseParts += FunctionResponsePart(
                                            call.name,
                                            kotlinx.serialization.json.buildJsonObject {
                                                put("pending_confirmation", kotlinx.serialization.json.JsonPrimitive(outcome.confirmation.commandOrTarget))
                                            },
                                        )
                                    }
                                }
                            }

                            if (pausedForConfirmation) {
                                emit("Waiting for your approval to run `${calls.joinToString { it.name }}`. Tap **Approve** or **Deny** above.")
                                return@flow
                            }
                            response = chat.sendMessage(content(role = "function") {
                                responseParts.forEach { part(it) }
                            })
                        }
                        val finalText = response.text
                        if (!finalText.isNullOrBlank()) {
                            val verifyNotes = if (mode != AiExecutionMode.PLAN) {
                                runCatching {
                                    autonomousAgent?.runPostEditVerificationPass(
                                        taskId = taskId,
                                        prompt = prompt,
                                        scope = scope,
                                        workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                                        engineOrigin = EngineOrigin.ONLINE,
                                    )
                                }.getOrNull().orEmpty()
                            } else {
                                performanceTracker?.recordTaskOutcome(taskId, EngineOrigin.ONLINE, prompt, succeeded = true)
                                emptyList()
                            }
                            val footer = if (verifyNotes.isNotEmpty()) {
                                "\n\n_Post-edit verification: ${verifyNotes.joinToString(" • ")}_"
                            } else ""
                            emit(finalText + footer)
                            return@flow
                        }
                    } else {
                        val buffer = StringBuilder()
                        chat.sendMessageStream(prompt).collect { chunk ->
                            val piece = chunk.text
                            if (!piece.isNullOrEmpty()) {
                                buffer.append(piece)
                                emit(buffer.toString())
                            }
                        }
                        if (buffer.isNotEmpty()) return@flow
                    }

                    emit(offlineDeterministicReply(prompt, workspaceSlugOrProjectId, scope, mode, taskId, onStepExecuted, onPendingConfirmation))
                return@flow
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val fallback = offlineDeterministicReply(prompt, workspaceSlugOrProjectId, scope, mode, taskId, onStepExecuted, onPendingConfirmation)
                emit("$fallback\n\n_(Offline fallback active — cloud Gemini note: ${e.localizedMessage ?: "unreachable"})_")
                return@flow
            }
        }

        emit(offlineDeterministicReply(prompt, workspaceSlugOrProjectId, scope, mode, taskId, onStepExecuted, onPendingConfirmation))
    }

    private suspend fun runByokAgentLoop(
        prompt: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        byokConfig: ByokProviderConfig,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        mode: AiExecutionMode,
        taskId: String,
        onStepExecuted: (AgentExecutionStep) -> Unit,
        onPendingConfirmation: (PendingToolConfirmation) -> Unit,
        onProgress: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemInstruction))
            history.filter { it.content.isNotBlank() && !it.isError }.forEach { msg ->
                put(JSONObject().put("role", if (msg.role == "user") "user" else "assistant").put("content", msg.content))
            }
            put(JSONObject().put("role", "user").put("content", prompt))
        }

        val openAiTools = JSONArray().apply {
            buildToolSpecs().forEach { decl ->
                val props = JSONObject()
                decl.parameters.forEach { (k, _) ->
                    props.put(k, JSONObject().put("type", "string").put("description", k))
                }
                put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject()
                            .put("name", decl.name)
                            .put("description", decl.description)
                            .put("parameters", JSONObject().put("type", "object").put("properties", props)),
                    ),
                )
            }
        }

        val endpoint = byokConfig.baseUrl.trimEnd('/') + "/chat/completions"
        val traceLog = StringBuilder()
        var stepCounter = 0

        while (stepCounter < 25) {
            val payload = JSONObject()
                .put("model", byokConfig.modelName.ifBlank { "gpt-4o" })
                .put("messages", messages)
                .put("tools", openAiTools)
                .put("temperature", 0.25)

            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${byokConfig.apiKey}")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val respJson = byokClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${raw.take(240)}")
                JSONObject(raw)
            }

            val choice = respJson.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val toolCalls = choice.optJSONArray("tool_calls")
            if (toolCalls == null || toolCalls.length() == 0) {
                return@withContext choice.optString("content", "Completed.")
            }

            messages.put(choice)
            for (i in 0 until toolCalls.length()) {
                stepCounter++
                val tc = toolCalls.getJSONObject(i)
                val fn = tc.getJSONObject("function")
                val name = fn.optString("name", "").ifBlank { "inspect_workspace" }
                val argsObj = runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrDefault(JSONObject())
                traceLog.append("• `#$stepCounter` `$name`\n")
                onProgress("BYOK Agent executing...\n$traceLog")

                val out = tools.invokeTool(taskId, stepCounter, name, argsObj, scope, workspaceSlugOrProjectId, mode)
                val toolOutput = when (out) {
                    is ToolExecutionOutcome.Executed -> {
                        onStepExecuted(out.step)
                        out.output
                    }
                    is ToolExecutionOutcome.Blocked -> out.reason
                    is ToolExecutionOutcome.NeedsConfirmation -> {
                        onPendingConfirmation(out.confirmation)
                        return@withContext "Waiting for your approval to run `$name` (`${out.confirmation.commandOrTarget}`)."
                    }
                }
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tc.optString("id", "call_$stepCounter"))
                        .put("content", toolOutput),
                )
            }
        }
        return@withContext "Reached maximum autonomous BYOK tool steps ($stepCounter)."
    }

    suspend fun offlineDeterministicReply(
        prompt: String,
        workspaceSlugOrProjectId: String,
        scope: EnvironmentScope,
        mode: AiExecutionMode = AiExecutionMode.STANDARD,
        taskId: String = "offline_${System.currentTimeMillis()}",
        onStepExecuted: (AgentExecutionStep) -> Unit = {},
        onPendingConfirmation: (PendingToolConfirmation) -> Unit = {},
    ): String {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()
        knowledgeEngine?.initialize()
        selfEvolutionEngine?.initialize()

        // Run the exact same AutonomousCodingAgent context pipeline offline so SKILL.md,
        // L1-L3 PersistentMemory, WeakSpots, and UnifiedBrainStore have 100% parity with Online AI.
        val prepared = runCatching {
            autonomousAgent?.prepareAgentContext(
                prompt = trimmed,
                role = ChatRole.CODER,
                scope = scope,
                workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                sessionId = taskId,
            )
        }.getOrNull()

        val isAuditRequest = listOf(
            "security audit", "code audit", "audit workspace", "audit code", "scan vulnerabilities",
            "codeql", "semgrep", "owasp", "find secrets", "vulnerability scan",
        ).any { lower.contains(it) }
        val isLanguageChoiceRequest = listOf(
            "why does", "why was", "why were", "why is", "language choice", "which language",
            "compare language", " vs ", "choose a language", "language philosophy", "language matrix",
        ).any { lower.contains(it) } && listOf(
            "c++", "rust", "golang", " go ", "java", "kotlin", "python", "typescript", "javascript",
            "c#", "csharp", "php", "ruby", "swift", "language", " c ",
        ).any { " $lower ".contains(it) || lower.contains(it.trim()) }
        val isRepoIngestRequest = (lower.startsWith("ingest ") || lower.startsWith("learn repo ")) &&
            lower.contains("github.com/")
        val isSelfUpgradeRequest = listOf(
            "self-upgrade", "self upgrade", "run evolution", "upgrade skill", "run self-upgrade cycle",
        ).any { lower.contains(it) }
        val isPerformanceReportRequest = listOf(
            "performance metrics", "performance report", "weak spots", "agent telemetry",
        ).any { lower.contains(it) }

        val (toolName, args) = when {
            isSelfUpgradeRequest -> "self_upgrade_skill" to JSONObject().put("action", "cycle")
            isPerformanceReportRequest -> "agent_performance_report" to JSONObject()
            isAuditRequest -> "security_audit_workspace" to JSONObject()
            isLanguageChoiceRequest -> "language_advisor" to JSONObject().put("query", trimmed)
            isRepoIngestRequest -> {
                val repoUrl = Regex("""https://github\.com/[^\s]+""").find(trimmed)?.value
                    ?: trimmed.substringAfter(" ").trim()
                "ingest_github_repo" to JSONObject().put("url", repoUrl)
            }
            lower.contains("cursor") && (lower.contains("termux") || lower.contains("setup") || lower.contains("install")) ->
                return """
                    Cursor IDE is a proprietary desktop Electron app and cannot run natively inside Android Termux.
                    Working alternatives on Android:
                    1. Connect Desktop Cursor via SSH to Termux:
                       `pkg install -y openssh && passwd && sshd` (connect to port 8022)
                    2. Run full VS Code (`code-server`) in Termux + AI CLI (`claude` / VS Ultra AI Agent):
                       `pkg install -y tur-repo code-server && code-server --bind-addr 127.0.0.1:8080 --auth none`
                """.trimIndent()
            lower.contains("claude") && (lower.contains("termux") || lower.contains("setup") || lower.contains("install")) ->
                return """
                    Claude Code Termux Terminal Setup:
                    1. Native Termux:
                       `pkg update && pkg install -y nodejs-lts git ripgrep && npm install -g @anthropic-ai/claude-code`
                       `export ANTHROPIC_API_KEY="your-key" && claude`
                    2. If native modules fail on Android Bionic, use Ubuntu via proot-distro:
                       `pkg install -y proot-distro && proot-distro install ubuntu`
                       `proot-distro login ubuntu --shared-tmp -- bash -lc "apt update && apt install -y curl git && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - && apt install -y nodejs && npm install -g @anthropic-ai/claude-code && claude"`
                """.trimIndent()
            (lower.contains("code-server") || (lower.contains("vs code") || lower.contains("vscode")) && lower.contains("termux")) ->
                return """
                    Termux VS Code Localhost (`code-server`) Setup:
                    1. `pkg update && pkg upgrade -y && pkg install -y tur-repo && pkg install -y code-server`
                    2. Allow VS Ultra launch:
                       `mkdir -p ~/.termux && echo "allow-external-apps=true" >> ~/.termux/termux.properties && termux-reload-settings`
                    3. Start on :8080:
                       `termux-wake-lock && code-server --bind-addr 127.0.0.1:8080 --auth none ~/workspace`
                """.trimIndent()
            (lower.contains("create command") || lower.contains("new command") || lower.contains("custom command") || lower.contains("alias")) ->
                return """
                    How to Create a New Custom Command in Linux / Termux:
                    1. Quick alias: `echo "alias ll='ls -la'" >> ~/.bashrc && source ~/.bashrc`
                    2. Global executable script:
                       `mkdir -p ~/.local/bin && cat << 'EOF' > ~/.local/bin/mycmd`
                       `#!/usr/bin/env bash`
                       `set -euo pipefail`
                       `echo "Args: $*"`
                       `EOF`
                       `chmod +x ~/.local/bin/mycmd && termux-fix-shebang ~/.local/bin/mycmd 2>/dev/null || true`
                """.trimIndent()
            lower.contains("symbol") || lower.contains("index") -> "index_workspace_symbols" to JSONObject()
            lower.startsWith("rollback ") -> "rollback_last_edit" to JSONObject().put("path", trimmed.substringAfter(" ").trim())
            lower.startsWith("grep ") -> "grep_regex" to JSONObject().put("pattern", trimmed.substringAfter(" ").trim())
            lower.contains("git status") -> "git_ops" to JSONObject().put("action", "status")
            lower.contains("git diff") -> "git_ops" to JSONObject().put("action", "diff")
            lower.contains("sync") -> "sync_environments" to JSONObject()
            lower.contains("active workspace") || lower.contains("inspect workspace") || lower == "inspect" ->
                "inspect_workspace" to JSONObject()
            lower.contains("port") || lower.contains("8080") || lower.contains("8081") ->
                "inspect_ports" to JSONObject()
            lower.startsWith("read ") ->
                "read_file" to JSONObject().put("path", trimmed.substringAfter(" ").trim())
            lower.startsWith("create file ") -> {
                val fileName = trimmed.substringAfter("create file ").trim().substringBefore(" ").ifBlank { "ai_note.txt" }
                "create_file" to JSONObject().put("path", fileName).put("content", "// Generated by VS Ultra Assistant\n")
            }
            lower.startsWith("delete ") ->
                "delete_file" to JSONObject().put("path", trimmed.substringAfter(" ").trim())
            lower.startsWith("mkdir ") ->
                "mkdir" to JSONObject().put("path", trimmed.substringAfter(" ").trim())
            lower.startsWith("search ") ->
                "search_project" to JSONObject().put("query", trimmed.substringAfter(" ").trim())
            lower.startsWith("run ") ->
                "run_terminal" to JSONObject().put("command", trimmed.substringAfter(" ").trim())
            lower.contains("localhost workspace") || lower.contains("create a localhost") || lower.contains("open localhost") ->
                "launch_localhost_workspace" to JSONObject()
            lower.contains("start server") -> "start_server" to JSONObject()
            lower.contains("stop server") -> "stop_server" to JSONObject()
            lower.contains("restart server") -> "restart_server" to JSONObject()
            lower.contains("logs") -> "read_logs" to JSONObject()
            lower.contains("test") -> "run_tests" to JSONObject()
            lower.contains("build") -> "build_app" to JSONObject()
            lower.contains("build doctor") || lower.contains("gradle doctor") || lower.contains("check sdk") ->
                "android_build_doctor" to JSONObject().put("action", "inspect")
            lower.contains("fix gradle") || lower.contains("fix sdk") ->
                "android_build_doctor" to JSONObject().put("action", "fix_and_verify")
            lower.contains("verify localhost") || lower.contains("browser check") ->
                "browser_use" to JSONObject().put("action", "verify_localhost").put("port", 8080)
            lower.startsWith("memory ") ->
                "memory_query" to JSONObject().put("query", trimmed.substringAfter(" ").trim())
            lower.contains("skills") ->
                "load_skill" to JSONObject()
            lower.startsWith("glob ") ->
                "glob_files" to JSONObject().put("pattern", trimmed.substringAfter(" ").trim())
            lower.contains("error") || lower.contains("diagnose") -> "diagnose_runtime" to JSONObject()
            lower.contains("restore") -> "restore_context" to JSONObject()
            lower.contains("checkpoint") -> "create_checkpoint" to JSONObject().put("summary", trimmed)
            else -> {
                val evolvedSkills = prepared?.matchedSkills?.filter { it.metadata.isEvolved }.orEmpty()
                val brainContext = prepared?.sharedBrainSummary?.ifBlank { null }
                    ?: knowledgeEngine?.buildSharedBrainPromptBlock(
                        query = trimmed,
                        workspaceFileNames = tools.listFilePaths(scope, workspaceSlugOrProjectId),
                    ).orEmpty()
                if (evolvedSkills.isNotEmpty()) {
                    val skillBlock = evolvedSkills.joinToString("\n\n") { doc ->
                        "### Applied Self-Learned Skill `${doc.metadata.id}` (v${doc.metadata.version})\n${doc.markdownBody}"
                    }
                    runCatching {
                        autonomousAgent?.runPostEditVerificationPass(
                            taskId = taskId,
                            prompt = trimmed,
                            scope = scope,
                            workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                            engineOrigin = EngineOrigin.OFFLINE,
                        )
                    }
                    return buildString {
                        appendLine(skillBlock)
                        if (brainContext.isNotBlank()) {
                            appendLine()
                            appendLine(brainContext.take(1200))
                        }
                    }.trim()
                } else if (brainContext.isNotBlank() && trimmed.length >= 6) {
                    "knowledge_query" to JSONObject().put("query", trimmed)
                } else {
                    performanceTracker?.recordTaskOutcome(taskId, EngineOrigin.OFFLINE, trimmed, succeeded = true)
                    return "Offline Workspace Assistant ready for `${scope.name}:$workspaceSlugOrProjectId` (${tools.allToolNames.size} tools active).\n" +
                        "Try: `Security audit`, `Why was Rust created vs Go`, `FastAPI React full-stack pattern`, `Run self-upgrade cycle`, `Performance metrics`, `Build doctor`, `Verify localhost`, `Skills`, `Memory query`, or `Diagnose runtime`."
                }
            }
        }

        return when (val outcome = tools.invokeTool(taskId, 1, toolName, args, scope, workspaceSlugOrProjectId, mode)) {
            is ToolExecutionOutcome.Executed -> {
                onStepExecuted(outcome.step)
                val verifyNotes = if (mode != AiExecutionMode.PLAN) {
                    runCatching {
                        autonomousAgent?.runPostEditVerificationPass(
                            taskId = taskId,
                            prompt = trimmed,
                            scope = scope,
                            workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                            engineOrigin = EngineOrigin.OFFLINE,
                        )
                    }.getOrNull().orEmpty()
                } else {
                    performanceTracker?.recordTaskOutcome(taskId, EngineOrigin.OFFLINE, trimmed, succeeded = true)
                    emptyList()
                }
                val evolvedMatches = prepared?.matchedSkills?.filter { it.metadata.isEvolved }.orEmpty()
                buildString {
                    append(outcome.output)
                    if (evolvedMatches.isNotEmpty()) {
                        appendLine("\n\n### Applied Self-Learned Rule Parity")
                        evolvedMatches.forEach { doc ->
                            appendLine("- **${doc.metadata.title}** (`${doc.metadata.id}` v${doc.metadata.version}):")
                            doc.markdownBody.lines()
                                .filter { it.startsWith("- ") }
                                .take(3)
                                .forEach { appendLine("  $it") }
                        }
                    }
                    if (verifyNotes.isNotEmpty()) {
                        append("\n\n_Post-edit verification: ${verifyNotes.joinToString(" • ")}_")
                    }
                }
            }
            is ToolExecutionOutcome.NeedsConfirmation -> {
                onPendingConfirmation(outcome.confirmation)
                "Confirmation required for `$toolName`: ${outcome.confirmation.commandOrTarget}. Tap **Approve** or **Deny** above."
            }
            is ToolExecutionOutcome.Blocked -> outcome.reason
        }
    }
}
