package com.vsultra.app.core.ai

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.runtime.RuntimeManager
import java.net.URI
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.SpringPhase
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

sealed interface ToolExecutionOutcome {
    data class Executed(val output: String, val step: AgentExecutionStep) : ToolExecutionOutcome
    data class NeedsConfirmation(val confirmation: PendingToolConfirmation) : ToolExecutionOutcome
    data class Blocked(val reason: String) : ToolExecutionOutcome
}

class AiWorkspaceTools(
    private val storage: InternalStorageManager,
    private val runtime: RuntimeManager,
    private val spring: SpringRecoveryEngine,
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    val allToolNames = listOf(
        "inspect_workspace",
        "read_file",
        "read_file_lines",
        "index_workspace_symbols",
        "create_file",
        "edit_file",
        "rollback_last_edit",
        "delete_file",
        "mkdir",
        "search_project",
        "inspect_dependencies",
        "run_terminal",
        "start_server",
        "stop_server",
        "restart_server",
        "inspect_ports",
        "read_logs",
        "run_tests",
        "build_app",
        "inspect_errors",
        "diagnose_runtime",
        "restore_context",
        "create_checkpoint",
        "grep_regex",
        "http_request",
        "git_ops",
        "sync_environments",
        "save_agent_memory",
        "read_agent_memory",
    )


    private fun snapshotFile(scope: EnvironmentScope, workspaceSlugOrProjectId: String, path: String): File {
        val safeName = storage.sanitizeSlug("${scope.name}_${workspaceSlugOrProjectId}_$path")
        val dir = File(storage.internalRecoveryEngineDir, "snapshots").apply { mkdirs() }
        return File(dir, "$safeName.bak")
    }

    private fun savePreEditSnapshot(scope: EnvironmentScope, workspaceSlugOrProjectId: String, path: String) {
        runCatching {
            val existing = storage.readFile(scope, workspaceSlugOrProjectId, path)
            snapshotFile(scope, workspaceSlugOrProjectId, path).writeText(existing)
        }
    }

    private fun resolveTargetPort(args: JSONObject, scope: EnvironmentScope, workspaceSlugOrProjectId: String): Int {
        val explicit = args.optInt("port", -1)
        if (explicit in 1024..65535) return explicit
        val matching = runtime.serverStatuses.value.values.firstOrNull {
            it.environmentScope == scope && it.workspaceSlug == workspaceSlugOrProjectId && it.isRunning
        }
        if (matching != null) return matching.port
        return if (scope == EnvironmentScope.INTERNAL_AI) 9100 else 8100
    }

    suspend fun invokeTool(
        taskId: String,
        stepIndex: Int,
        toolName: String,
        args: JSONObject,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        executionMode: AiExecutionMode,
        confirmedByUser: Boolean = false,
    ): ToolExecutionOutcome {
        val mutatingTools = setOf(
            "create_file", "edit_file", "delete_file", "mkdir", "rollback_last_edit", "git_ops",
            "start_server", "stop_server", "restart_server", "run_terminal",
        )
        if (executionMode == AiExecutionMode.PLAN && toolName in mutatingTools) {
            return ToolExecutionOutcome.Blocked("Plan Mode is read-only; '$toolName' was skipped.")
        }

        val isGitCommit = toolName == "git_ops" && args.optString("action", "status").lowercase() == "add_commit"
        if (!confirmedByUser && (toolName == "delete_file" || toolName == "run_terminal" || isGitCommit)) {
            val target = args.optString("path", args.optString("command", toolName)).ifBlank { toolName }
            val title = if (toolName == "delete_file") "Confirm File Deletion" else "Confirm Terminal Execution"
            val reason = if (toolName == "delete_file") {
                "Deleting workspace files is permanent inside ${scope.name}/$workspaceSlugOrProjectId."
            } else {
                "Running shell commands inside ${scope.name}/$workspaceSlugOrProjectId requires your approval."
            }
            return ToolExecutionOutcome.NeedsConfirmation(
                PendingToolConfirmation(
                    id = "conf_${System.currentTimeMillis()}",
                    title = title,
                    reason = reason,
                    commandOrTarget = target,
                    toolName = toolName,
                    argsJson = args.toString(),
                    scope = scope,
                    workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                ),
            )
        }

        val idemKey = "$taskId:$toolName:${args.optString("path", args.optString("port", "0"))}"
        val output = when (toolName) {
            "inspect_workspace" -> {
                val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                "Workspace=$workspaceSlugOrProjectId Scope=${scope.name} Files=${files.size}\n" +
                    files.take(25).joinToString("\n") { "- ${it.relativePath} (${it.language}, ${it.sizeBytes}B)" }
            }

            "read_file" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) "Error: missing required 'path' argument for read_file."
                else runCatching { storage.readFile(scope, workspaceSlugOrProjectId, path) }
                    .getOrElse { "Error reading $path: ${it.message}" }
            }

            "read_file_lines" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for read_file_lines."
                } else {
                    runCatching {
                        val lines = storage.readFile(scope, workspaceSlugOrProjectId, path).lines()
                        val start = args.optInt("startLine", 1).coerceIn(1, lines.size.coerceAtLeast(1))
                        val end = args.optInt("endLine", (start + 119)).coerceIn(start, lines.size.coerceAtLeast(1))
                        val numbered = (start..end).joinToString("
") { ln -> "$ln: ${lines[ln - 1]}" }
                        "$path (lines $start-$end of ${lines.size}):
$numbered"
                    }.getOrElse { "Error reading $path: ${it.message}" }
                }
            }

            "index_workspace_symbols" -> {
                val symbolRegex = Regex("""^\s*(?:export\s+)?(?:suspend\s+)?(?:class|interface|object|enum\s+class|data\s+class|fun|function|def|const|val)\s+([A-Za-z_][A-Za-z0-9_]*)""")
                val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                    .filter { !it.isDirectory && it.previewContent.isNotEmpty() }
                val indexLines = mutableListOf<String>()
                for (f in files.take(40)) {
                    val syms = mutableListOf<String>()
                    f.previewContent.lines().forEachIndexed { idx, line ->
                        val m = symbolRegex.find(line)
                        if (m != null && syms.size < 15) {
                            syms += "${m.groupValues[1]}:${idx + 1}"
                        }
                    }
                    if (syms.isNotEmpty()) {
                        indexLines += "${f.relativePath} -> ${syms.joinToString(", ")}"
                    }
                }
                if (indexLines.isEmpty()) "No code symbols indexed (${files.size} files scanned)."
                else "Workspace Symbol Index (${indexLines.size} files):
" + indexLines.joinToString("
")
            }

            "rollback_last_edit" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing 'path' argument for rollback_last_edit."
                } else {
                    val snap = snapshotFile(scope, workspaceSlugOrProjectId, path)
                    if (!snap.exists()) {
                        "No pre-edit snapshot found for $path."
                    } else {
                        val previous = snap.readText()
                        storage.writeFile(scope, workspaceSlugOrProjectId, path, previous)
                        "Rolled back $path to previous snapshot (${previous.length} chars)."
                    }
                }
            }

            "create_file" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for create_file."
                } else {
                    val content = args.optString("content", "// Created by VS Ultra AI Workspace\n")
                    val didWrite = spring.runIdempotentStep(taskId, idemKey, "$toolName $path") {
                        savePreEditSnapshot(scope, workspaceSlugOrProjectId, path)
                        storage.writeFile(scope, workspaceSlugOrProjectId, path, content)
                        spring.recordModifiedFile(taskId, path)
                    }
                    if (didWrite == null) "Skipped duplicate write for $path (already recorded by Spring idempotency)."
                    else "Wrote $path (${content.length} chars) into ${scope.name}/$workspaceSlugOrProjectId."
                }
            }

            "edit_file" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for edit_file."
                } else {
                    val oldText = args.optString("oldText", "")
                    val newText = args.optString("newText", "")
                    val fallbackContent = args.optString("content", "")
                    runCatching {
                        val existing = storage.readFile(scope, workspaceSlugOrProjectId, path)
                        val updated = when {
                            oldText.isNotEmpty() -> {
                                require(existing.contains(oldText)) { "Target snippet 'oldText' not found in $path." }
                                existing.replaceFirst(oldText, newText)
                            }
                            fallbackContent.isNotEmpty() -> fallbackContent
                            else -> error("Provide 'oldText'+'newText' or 'content' for edit_file.")
                        }
                        savePreEditSnapshot(scope, workspaceSlugOrProjectId, path)
                        storage.writeFile(scope, workspaceSlugOrProjectId, path, updated)
                        spring.recordModifiedFile(taskId, path)
                        val oldLines = existing.lines().size
                        val newLines = updated.lines().size
                        val delta = newLines - oldLines
                        val deltaStr = if (delta >= 0) "+$delta" else "$delta"
                        "Edited $path ($deltaStr lines, snapshot saved for rollback) in ${scope.name}/$workspaceSlugOrProjectId."
                    }.getOrElse { "Error editing $path: ${it.message}" }
                }
            }

            "delete_file" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for delete_file."
                } else {
                    val ok = storage.deletePath(scope, workspaceSlugOrProjectId, path)
                    if (ok) "Deleted $path from $workspaceSlugOrProjectId." else "Path not found: $path"
                }
            }

            "mkdir" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for mkdir."
                } else {
                    val ok = storage.createDirectory(scope, workspaceSlugOrProjectId, path)
                    if (ok) "Directory ready: $path" else "Failed to create directory: $path"
                }
            }

            "search_project" -> {
                val query = args.optString("query", "").trim()
                if (query.isEmpty()) {
                    "Error: missing 'query' argument for search_project."
                } else {
                    val matches = storage.searchWorkspaceFiles(scope, workspaceSlugOrProjectId, query)
                    if (matches.isEmpty()) "No matches for '$query'."
                    else matches.take(30).joinToString("\n") {
                        "${it.relativePath}${if (it.lineNumber > 0) ":${it.lineNumber}" else ""} — ${it.snippet}"
                    }
                }
            }

            "inspect_dependencies" -> {
                val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                    .filter { it.name in setOf("package.json", "requirements.txt", "build.gradle.kts", "pom.xml") }
                if (files.isEmpty()) "No standard dependency manifests present."
                else files.joinToString("\n---\n") { "${it.relativePath}:\n${it.previewContent.take(1200)}" }
            }

            "run_terminal" -> {
                val cmd = args.optString("command", "ws-info").ifBlank { "ws-info" }
                val res = runtime.executeCommand(cmd, scope, workspaceSlugOrProjectId)
                "exit=${res.exitCode} (${res.durationMs}ms)\n${res.stdout}\n${res.stderr}".trim()
            }

            "start_server" -> {
                val port = resolveTargetPort(args, scope, workspaceSlugOrProjectId)
                val res = runtime.startLocalWorkspaceServer(port, workspaceSlugOrProjectId, workspaceSlugOrProjectId, scope)
                res.fold(
                    onSuccess = { "Server listening at ${it.url} (health=${it.healthStatus})" },
                    onFailure = { "Failed to start server: ${it.message}" },
                )
            }

            "stop_server" -> {
                val port = resolveTargetPort(args, scope, workspaceSlugOrProjectId)
                runtime.stopServer(port)
                "Stopped server on port $port."
            }

            "restart_server" -> {
                val port = resolveTargetPort(args, scope, workspaceSlugOrProjectId)
                runtime.restartServer(port).fold(
                    onSuccess = { "Restarted server on ${it.url} (${it.healthStatus})" },
                    onFailure = { "Restart failed: ${it.message}" },
                )
            }

            "inspect_ports" -> {
                val statuses = runtime.serverStatuses.value
                val termux8080 = runtime.probeTcpPort("127.0.0.1", 8080)
                val activeList = statuses.values.sortedBy { it.port }.joinToString(", ") {
                    ":${it.port}(${it.role.name}:${it.healthStatus})"
                }.ifBlank { "none" }
                "Termux code-server :8080 reachable=$termux8080\nManaged servers=$activeList"
            }

            "read_logs" -> {
                val port = resolveTargetPort(args, scope, workspaceSlugOrProjectId)
                val logs = runtime.getServerLogs(port)
                if (logs.isEmpty()) "No server logs on port $port yet." else logs.takeLast(20).joinToString("\n")
            }

            "run_tests", "build_app" -> {
                val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                val names = files.map { it.name }.toSet()
                val cmd = when {
                    "package.json" in names -> if (toolName == "run_tests") "npm test" else "npm run build"
                    "requirements.txt" in names -> if (toolName == "run_tests") "python3 -m pytest" else "python3 -m py_compile *.py"
                    "build.gradle.kts" in names -> if (toolName == "run_tests") "./gradlew test" else "./gradlew assembleDebug"
                    else -> null
                }
                if (cmd == null) {
                    val htmlCount = files.count { it.name.endsWith(".html") || it.name.endsWith(".js") || it.name.endsWith(".ts") }
                    "Static workspace check ($toolName): ${files.size} files ($htmlCount web assets). No package.json/Gradle/pytest manifest found."
                } else {
                    val res = runtime.executeCommand(cmd, scope, workspaceSlugOrProjectId)
                    "Executed `$cmd` -> exit=${res.exitCode} (${res.durationMs}ms)\n${res.stdout.take(400)}\n${res.stderr.take(300)}".trim()
                }
            }

            "inspect_errors", "diagnose_runtime" -> {
                val cp = spring.activeCheckpoint.value
                val unhealthyServers = runtime.serverStatuses.value.values.filter { !it.isRunning || it.healthStatus !in setOf("HEALTHY", "API_HEALTHY") }
                val crashedEntries = runtime.registry.records.value.filter { it.state == RuntimeLifecycleState.CRASHED || !it.lastError.isNullOrBlank() }
                val recentErrors = runtime.getRecentRuntimeErrors()
                val issues = buildList {
                    if (cp?.lastError != null) add("SpringLastError=${cp.lastError}")
                    unhealthyServers.forEach { add("Server :${it.port} (${it.role.label})=${it.healthStatus}") }
                    crashedEntries.forEach { add("Registry ${it.workspaceId}:${it.role.name} state=${it.state.name} err=${it.lastError}") }
                    recentErrors.takeLast(8).forEach { add("LiveError: $it") }
                }
                if (issues.isEmpty()) {
                    "Runtime Healthy. TermuxInstalled=${runtime.isTermuxInstalled()}, ActiveSpringPhase=${cp?.phase?.name ?: "IDLE"}, RunningServers=${runtime.serverStatuses.value.size}"
                } else {
                    "Runtime Diagnostics (${issues.size} issue(s)):\n" + issues.joinToString("\n") { "- $it" }
                }
            }

            "restore_context" -> {
                val interrupted = spring.loadLatestInterruptedCheckpoint()
                if (interrupted != null) {
                    val rec = spring.performAutonomousRecovery(interrupted)
                    "Spring Recovered Task=${rec.taskId} at '${rec.currentStep}' (${rec.completedIdempotencyKeys.size} keys preserved)."
                } else {
                    "No interrupted checkpoint pending."
                }
            }

            "create_checkpoint" -> {
                val summary = args.optString("summary", "Manual workspace checkpoint")
                val cp = spring.startOrUpdateTask(
                    taskId = taskId,
                    projectId = workspaceSlugOrProjectId,
                    workspaceId = workspaceSlugOrProjectId,
                    scope = scope,
                    summary = summary,
                    step = "Checkpoint saved",
                    phase = SpringPhase.PAUSED,
                )
                "Saved Spring checkpoint ${cp.taskId}."
            }


            "grep_regex" -> {
                val pattern = args.optString("pattern", "").trim()
                if (pattern.isEmpty()) {
                    "Error: missing 'pattern' for grep_regex."
                } else {
                    runCatching {
                        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
                        val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
                            .filter { !it.isDirectory && it.previewContent.isNotEmpty() }
                        val hits = mutableListOf<String>()
                        for (f in files) {
                            f.previewContent.lines().forEachIndexed { idx, line ->
                                if (regex.containsMatchIn(line) && hits.size < 60) {
                                    hits += "${f.relativePath}:${idx + 1}: ${line.trim().take(140)}"
                                }
                            }
                        }
                        if (hits.isEmpty()) "No regex matches for /$pattern/."
                        else "Regex matches (${hits.size}):
" + hits.joinToString("
")
                    }.getOrElse { "Invalid regex '$pattern': ${it.message}" }
                }
            }

            "http_request" -> {
                val url = args.optString("url", "").trim()
                val method = args.optString("method", "GET").uppercase()
                val body = args.optString("body", "")
                if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                    "Error: http_request requires an http:// or https:// URL."
                } else {
                    val parsedUri = runCatching { URI(url) }.getOrNull()
                    val host = parsedUri?.host?.lowercase().orEmpty()
                    val scheme = parsedUri?.scheme?.lowercase().orEmpty()
                    val isSafeLoopback = scheme == "http" && (host == "127.0.0.1" || host == "localhost")
                    val isBlockedPrivate = host.startsWith("169.254.") || host.startsWith("10.") ||
                        host.startsWith("192.168.") || host == "0.0.0.0" ||
                        host.matches(Regex("""172\.(1[6-9]|2\d|3[01])\..*"""))
                    if (!isSafeLoopback && (scheme != "https" || host.isBlank() || isBlockedPrivate)) {
                        "Blocked SSRF: http_request only permits http://127.0.0.1, http://localhost, or public https:// endpoints."
                    } else runCatching {
                        val reqBody = if (method in setOf("POST", "PUT", "PATCH")) {
                            body.toRequestBody("application/json".toMediaTypeOrNull())
                        } else null
                        val req = Request.Builder().url(url).method(method, reqBody).build()
                        httpClient.newCall(req).execute().use { resp ->
                            val respText = resp.body?.string()?.take(2000).orEmpty()
                            "HTTP ${resp.code} ${resp.message}
$respText".trim()
                        }
                    }.getOrElse { "HTTP request failed: ${it.message}" }
                }
            }

            "git_ops" -> {
                val action = args.optString("action", "status").lowercase()
                val cmd = when (action) {
                    "status" -> "git status --short"
                    "diff" -> "git diff --stat && git diff"
                    "log" -> "git log -n 10 --oneline"
                    "add_commit" -> {
                        val msg = args.optString("message", "AI workspace update").replace(""", "'")
                        "git add -A && git commit -m "$msg""
                    }
                    else -> "git status"
                }
                val res = runtime.executeCommand(cmd, scope, workspaceSlugOrProjectId)
                "git ($action) exit=${res.exitCode}:
${res.stdout.take(1500)}
${res.stderr.take(400)}".trim()
            }

            "sync_environments" -> {
                val count = storage.syncLinkedProjectBidirectional("ai_internal_default", workspaceSlugOrProjectId)
                "Bidirectionally synced $count file(s) between AI Internal and $workspaceSlugOrProjectId."
            }

            "save_agent_memory" -> {
                val key = args.optString("key", "architecture").trim().ifBlank { "architecture" }
                val note = args.optString("note", "").trim()
                if (note.isEmpty()) {
                    "Error: 'note' cannot be empty."
                } else {
                    val memFile = File(storage.internalAiContextDir, "agent_memory.json")
                    val json = if (memFile.exists()) runCatching { JSONObject(memFile.readText()) }.getOrDefault(JSONObject()) else JSONObject()
                    json.put(key, note)
                    memFile.writeText(json.toString(2))
                    "Saved persistent agent memory key='$key'."
                }
            }

            "read_agent_memory" -> {
                val memFile = File(storage.internalAiContextDir, "agent_memory.json")
                if (!memFile.exists()) "No persistent agent memory saved yet."
                else memFile.readText().take(4000)
            }

            else -> "Unknown tool: $toolName"
        }

        val redactedOutput = CommandSafetyValidator.redactSecrets(output).take(8_000)
        val step = AgentExecutionStep(
            id = "step_${System.currentTimeMillis()}_$stepIndex",
            stepIndex = stepIndex,
            toolName = toolName,
            targetScope = "${scope.name}:$workspaceSlugOrProjectId",
            detail = redactedOutput.take(180),
        )
        return ToolExecutionOutcome.Executed(redactedOutput, step)
    }
}
