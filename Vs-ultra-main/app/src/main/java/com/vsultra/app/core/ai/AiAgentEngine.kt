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
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.ChatMessage
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PendingToolConfirmation
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
) {
    private val byokClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun buildToolDeclarations(): List<FunctionDeclaration> = listOf(
        FunctionDeclaration("inspect_workspace", "Lists files, languages, and sizes in the active workspace.", emptyMap()),
        FunctionDeclaration("index_workspace_symbols", "Builds a symbol index (classes, functions, exports) across workspace files.", emptyMap()),
        FunctionDeclaration(
            "read_file",
            "Reads the text content of a file at relative path.",
            mapOf("path" to Schema.string("Relative file path inside workspace")),
        ),
        FunctionDeclaration(
            "read_file_lines",
            "Reads a specific line range (startLine..endLine) of a file with line numbers.",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "startLine" to Schema.integer("1-based start line"),
                "endLine" to Schema.integer("1-based end line"),
            ),
            optionalParameters = listOf("startLine", "endLine"),
        ),
        FunctionDeclaration(
            "create_file",
            "Creates or overwrites a file with the specified content (auto-saves rollback snapshot).",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "content" to Schema.string("Full file text content"),
            ),
        ),
        FunctionDeclaration(
            "edit_file",
            "Edits an existing file by replacing oldText with newText, or writing content (auto-saves rollback snapshot).",
            mapOf(
                "path" to Schema.string("Relative file path"),
                "oldText" to Schema.string("Exact existing snippet to replace"),
                "newText" to Schema.string("Replacement text"),
            ),
        ),
        FunctionDeclaration(
            "rollback_last_edit",
            "Restores the pre-edit snapshot of a file modified by edit_file or create_file.",
            mapOf("path" to Schema.string("Relative file path to rollback")),
        ),
        FunctionDeclaration(
            "delete_file",
            "Deletes a file or directory (requires user confirmation).",
            mapOf("path" to Schema.string("Relative path to delete")),
        ),
        FunctionDeclaration(
            "mkdir",
            "Creates a directory in the workspace.",
            mapOf("path" to Schema.string("Relative directory path")),
        ),
        FunctionDeclaration(
            "search_project",
            "Searches workspace filenames and text contents for a query string.",
            mapOf("query" to Schema.string("Search keyword or symbol")),
        ),
        FunctionDeclaration(
            "grep_regex",
            "Runs a regex search across all workspace text files with file:line results.",
            mapOf("pattern" to Schema.string("Regular expression pattern")),
        ),
        FunctionDeclaration("inspect_dependencies", "Inspects package.json, requirements.txt, build.gradle.kts, or pom.xml.", emptyMap()),
        FunctionDeclaration(
            "run_terminal",
            "Runs a shell or ws-* command in the workspace (requires confirmation).",
            mapOf("command" to Schema.string("Shell command to execute")),
        ),
        FunctionDeclaration(
            "start_server",
            "Starts the local loopback workspace dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        FunctionDeclaration(
            "stop_server",
            "Stops a running local loopback dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        FunctionDeclaration(
            "restart_server",
            "Restarts a running local loopback dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        FunctionDeclaration("inspect_ports", "Checks active managed ports and Termux code-server port 8080.", emptyMap()),
        FunctionDeclaration(
            "read_logs",
            "Reads recent HTTP logs from the local dev server.",
            mapOf("port" to Schema.integer("Optional port number")),
            optionalParameters = listOf("port"),
        ),
        FunctionDeclaration("run_tests", "Runs workspace test suite or static check.", emptyMap()),
        FunctionDeclaration("build_app", "Runs workspace build command or static verification.", emptyMap()),
        FunctionDeclaration("inspect_errors", "Inspects live WebView JS console errors, terminal stderr, server, and Spring errors.", emptyMap()),
        FunctionDeclaration("diagnose_runtime", "Diagnoses runtime health, Termux availability, and server status.", emptyMap()),
        FunctionDeclaration("restore_context", "Recovers the latest interrupted Spring checkpoint.", emptyMap()),
        FunctionDeclaration(
            "create_checkpoint",
            "Saves a manual Spring context checkpoint.",
            mapOf("summary" to Schema.string("Short checkpoint summary")),
            optionalParameters = listOf("summary"),
        ),
        FunctionDeclaration(
            "http_request",
            "Sends an HTTP request to test a local dev server or REST API endpoint.",
            mapOf(
                "url" to Schema.string("http:// or https:// URL"),
                "method" to Schema.string("GET, POST, PUT, DELETE"),
                "body" to Schema.string("Optional JSON body"),
            ),
            optionalParameters = listOf("method", "body"),
        ),
        FunctionDeclaration(
            "git_ops",
            "Runs Git operations in workspace: status, diff, log, or add_commit.",
            mapOf(
                "action" to Schema.string("status | diff | log | add_commit"),
                "message" to Schema.string("Commit message when action is add_commit"),
            ),
            optionalParameters = listOf("message"),
        ),
        FunctionDeclaration("sync_environments", "Bidirectionally syncs AI Internal workspace with active User Workspace.", emptyMap()),
        FunctionDeclaration(
            "save_agent_memory",
            "Saves persistent project architecture notes or conventions across sessions.",
            mapOf(
                "key" to Schema.string("Memory key"),
                "note" to Schema.string("Architecture fact or rule"),
            ),
        ),
        FunctionDeclaration("read_agent_memory", "Reads persistent project architecture memory saved across sessions.", emptyMap()),
    )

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
            if (role == ChatRole.ARCHITECT || role == ChatRole.DEBUGGER || mode == AiExecutionMode.AUTONOMOUS || prompt.length > 160) {
                "gemini-2.5-pro"
            } else {
                "gemini-2.5-flash"
            }
        } else {
            capability.id
        }

        val systemInstructionText = """
            You are VS Ultra's Principal Polyglot AI Software Engineer (Codex / Cursor-class autonomous coding agent), acting as ${role.label} (${role.shortDesc}).
            Execution Mode: ${mode.label}. Target Scope: ${scope.name} ($workspaceSlugOrProjectId). Active Engine: $resolvedModelName.
            Workspace files snapshot:
            $workspaceFileListSummary
            Engineering capabilities across ANY environment (Android/Kotlin, Web/TS/React/Next.js, Node/Express, Python/FastAPI, Rust, Go, C/C++, Docker, SQL, Firebase, Termux Linux):
            1. Explore deeply before editing: call `read_agent_memory`, `index_workspace_symbols`, `grep_regex`, or `read_file_lines`.
            2. Write complete, production-ready, zero-placeholder code. Use `edit_file` (`oldText`/`newText`) for surgical multi-file refactors or `create_file` for new modules (snapshots auto-save for `rollback_last_edit`).
            3. Self-heal autonomously: after writing code in Standard/Autonomous mode, run `run_tests`, `build_app`, `http_request` (for live endpoints), and `inspect_errors` (captures WebView JS console & terminal stderr). Fix any issues before concluding.
            4. Persist key architecture decisions with `save_agent_memory` and use `sync_environments` when bridging AI Internal & User workspaces.
            ${KnowledgeDocs.linuxAndTermuxMastery}
            NEVER ask for or output Owner Security Codes, PINs, or private API tokens.
        """.trimIndent()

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
                emit(result)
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
                            emit(finalText)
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
            buildToolDeclarations().forEach { decl ->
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

        val (toolName, args) = when {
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
            lower.contains("start server") -> "start_server" to JSONObject()
            lower.contains("stop server") -> "stop_server" to JSONObject()
            lower.contains("restart server") -> "restart_server" to JSONObject()
            lower.contains("logs") -> "read_logs" to JSONObject()
            lower.contains("test") -> "run_tests" to JSONObject()
            lower.contains("build") -> "build_app" to JSONObject()
            lower.contains("error") || lower.contains("diagnose") -> "diagnose_runtime" to JSONObject()
            lower.contains("restore") -> "restore_context" to JSONObject()
            lower.contains("checkpoint") -> "create_checkpoint" to JSONObject().put("summary", trimmed)
            else -> return "Offline Workspace Assistant ready for `${scope.name}:$workspaceSlugOrProjectId` (29 tools active).\n" +
                "Try: `Active workspace`, `Index symbols`, `Grep TODO`, `Read index.html`, `Create file ai_sync_check.ts`, `Git status`, `Run ws-info`, `Diagnose runtime`, or `Rollback <path>`."
        }

        return when (val outcome = tools.invokeTool(taskId, 1, toolName, args, scope, workspaceSlugOrProjectId, mode)) {
            is ToolExecutionOutcome.Executed -> {
                onStepExecuted(outcome.step)
                outcome.output
            }
            is ToolExecutionOutcome.NeedsConfirmation -> {
                onPendingConfirmation(outcome.confirmation)
                "Confirmation required for `$toolName`: ${outcome.confirmation.commandOrTarget}. Tap **Approve** or **Deny** above."
            }
            is ToolExecutionOutcome.Blocked -> outcome.reason
        }
    }
}
