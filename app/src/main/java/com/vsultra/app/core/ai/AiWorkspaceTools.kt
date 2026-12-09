package com.vsultra.app.core.ai

import com.vsultra.app.core.agent.AgentBrowserSubsystem
import com.vsultra.app.core.agent.AgentPerformanceTracker
import com.vsultra.app.core.agent.AndroidBuildDoctor
import com.vsultra.app.core.agent.BackgroundProcessManager
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SelfEvolutionEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.agent.TaskPlanManager
import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.PlanChecklistStatus
import com.vsultra.app.domain.RuntimeLifecycleState
import com.vsultra.app.domain.SpringPhase
import com.vsultra.app.domain.WorkflowApproach
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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
    val memoryEngine: PersistentMemoryEngine? = null,
    val skillRegistry: SkillRegistryManager? = null,
    val browserSubsystem: AgentBrowserSubsystem? = null,
    val buildDoctor: AndroidBuildDoctor? = null,
    val taskPlanManager: TaskPlanManager? = null,
    val backgroundProcessManager: BackgroundProcessManager? = null,
    val knowledgeEngine: GitHubKnowledgeEngine? = null,
    val performanceTracker: AgentPerformanceTracker? = null,
    val selfEvolutionEngine: SelfEvolutionEngine? = null,
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    val allToolNames = listOf(
        "inspect_workspace",
        "read_file",
        "read_file_lines",
        "read_file_range",
        "index_workspace_symbols",
        "glob_files",
        "grep_search",
        "create_file",
        "edit_file",
        "apply_exact_patch",
        "rollback_last_edit",
        "delete_file",
        "mkdir",
        "search_project",
        "inspect_dependencies",
        "run_terminal",
        "pty_shell_exec",
        "background_process_manager",
        "start_server",
        "launch_localhost_workspace",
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
        "web_search",
        "fetch_docs",
        "browser_use",
        "android_build_doctor",
        "load_skill",
        "import_skill",
        "task_plan",
        "memory_query",
        "memory_save_graph",
        "git_ops",
        "sync_environments",
        "save_agent_memory",
        "read_agent_memory",
        "knowledge_query",
        "language_advisor",
        "security_audit_workspace",
        "ingest_github_repo",
        "self_upgrade_skill",
        "agent_performance_report",
    )

    fun listFilePaths(scope: EnvironmentScope, workspaceSlugOrProjectId: String): List<String> =
        runCatching {
            storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId).map { it.relativePath }
        }.getOrDefault(emptyList())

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

    private fun isMutatingShellCommand(command: String): Boolean {
        val lower = command.lowercase().trim()
        return CommandSafetyValidator.validate(command).requiresConfirmation ||
            listOf("mv ", "cp ", "mkdir ", "touch ", "sed -i", "npm install", "pip install", "pkg install", "apt ", "git commit", "git checkout", "git reset")
                .any { lower.contains(it) } ||
            lower.contains(" > ") || lower.contains(">>")
    }

    private fun globToRegex(glob: String): Regex {
        val clean = glob.trim().replace("\\", "/")
        val sb = StringBuilder("^")
        var i = 0
        while (i < clean.length) {
            when {
                clean.startsWith("**/", i) -> {
                    sb.append("(?:.*/)?")
                    i += 3
                }
                clean.startsWith("**", i) -> {
                    sb.append(".*")
                    i += 2
                }
                clean[i] == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                clean[i] == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                clean[i] in ".+^$()[]{}|\\" -> {
                    sb.append('\\').append(clean[i])
                    i++
                }
                else -> {
                    sb.append(clean[i])
                    i++
                }
            }
        }
        sb.append("$")
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length
        }
        return count
    }

    private fun jsonArrayToStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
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
        val browserAction = args.optString("action", "verify_localhost").lowercase()
        val doctorAction = args.optString("action", "inspect").lowercase()
        val bgAction = args.optString("action", "list").lowercase()
        val upgradeAction = args.optString("action", "cycle").lowercase()
        val mutatingTools = setOf(
            "create_file", "edit_file", "apply_exact_patch", "delete_file", "mkdir", "rollback_last_edit",
            "git_ops", "start_server", "launch_localhost_workspace", "stop_server", "restart_server",
            "run_terminal", "import_skill", "ingest_github_repo", "self_upgrade_skill",
        )
        val isMutatingDynamic = toolName in mutatingTools ||
            (toolName == "pty_shell_exec" && isMutatingShellCommand(args.optString("command", ""))) ||
            (toolName == "browser_use" && browserAction in setOf("click", "fill")) ||
            (toolName == "android_build_doctor" && doctorAction == "fix_and_verify") ||
            (toolName == "background_process_manager" && bgAction in setOf("start", "stop"))

        if (executionMode == AiExecutionMode.PLAN && isMutatingDynamic) {
            return ToolExecutionOutcome.Blocked("Plan Mode is read-only; '$toolName' was skipped.")
        }

        val targetSkillId = args.optString("skillId", "").trim()
        val needsLockedSkillConfirm = toolName == "self_upgrade_skill" &&
            targetSkillId.isNotBlank() &&
            skillRegistry?.catalog?.value?.any { it.id == targetSkillId && it.isUserLocked } == true &&
            upgradeAction !in setOf("lock", "unlock", "rollback", "cycle")

        val isGitCommit = toolName == "git_ops" && args.optString("action", "status").lowercase() == "add_commit"
        val needsPtyConfirm = toolName == "pty_shell_exec" && isMutatingShellCommand(args.optString("command", ""))
        val needsBrowserConfirm = toolName == "browser_use" && browserAction in setOf("click", "fill")
        if (!confirmedByUser && (toolName == "delete_file" || toolName == "run_terminal" || isGitCommit || needsPtyConfirm || needsBrowserConfirm || needsLockedSkillConfirm)) {
            val target = when {
                needsBrowserConfirm -> "$browserAction ${args.optString("selector", "")}".trim()
                needsLockedSkillConfirm -> targetSkillId
                else -> args.optString("path", args.optString("command", toolName)).ifBlank { toolName }
            }
            val title = when {
                toolName == "delete_file" -> "Confirm File Deletion"
                needsBrowserConfirm -> "Confirm Browser Interaction"
                needsLockedSkillConfirm -> "Confirm Updating User-Locked Skill"
                else -> "Confirm Terminal Execution"
            }
            val reason = when {
                toolName == "delete_file" -> "Deleting workspace files is permanent inside ${scope.name}/$workspaceSlugOrProjectId."
                needsBrowserConfirm -> "Automated browser '$browserAction' modifies live page state."
                needsLockedSkillConfirm -> "Skill '$targetSkillId' is user-locked. Confirm before overwriting it."
                else -> "Running shell commands inside ${scope.name}/$workspaceSlugOrProjectId requires your approval."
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

            "read_file_lines", "read_file_range" -> {
                val path = args.optString("path", "").trim()
                if (path.isEmpty()) {
                    "Error: missing required 'path' argument for $toolName."
                } else {
                    runCatching {
                        val lines = storage.readFile(scope, workspaceSlugOrProjectId, path).lines()
                        val start = args.optInt("startLine", args.optInt("offset", 1)).coerceIn(1, lines.size.coerceAtLeast(1))
                        val limitArg = args.optInt("limit", 120).coerceIn(1, 400)
                        val defaultEnd = start + limitArg - 1
                        val end = args.optInt("endLine", defaultEnd).coerceIn(start, lines.size.coerceAtLeast(1))
                        val numbered = (start..end).joinToString("\n") { ln -> "$ln: ${lines[ln - 1]}" }
                        "$path (lines $start-$end of ${lines.size}):\n$numbered"
                    }.getOrElse { "Error reading $path: ${it.message}" }
                }
            }

            "glob_files" -> {
                val pattern = args.optString("pattern", "*").ifBlank { "*" }
                val baseDir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
                val regex = globToRegex(pattern)
                val matches = mutableListOf<String>()
                baseDir.walkTopDown().maxDepth(8).filter { it != baseDir }.forEach { f ->
                    val rel = f.relativeTo(baseDir).path.replace(File.separatorChar, '/')
                    val skip = rel.startsWith(".git/") || rel.startsWith("build/") || rel.startsWith(".gradle/") || rel.startsWith("node_modules/")
                    if (!skip && f.isFile && (regex.matches(rel) || regex.matches(f.name))) {
                        matches += "$rel (${f.length()}B)"
                    }
                }
                if (matches.isEmpty()) "No files matched glob '$pattern'."
                else "Glob '$pattern' (${matches.size} match(es)):\n" + matches.take(80).joinToString("\n")
            }

            "grep_search" -> {
                val pattern = args.optString("pattern", args.optString("query", "")).trim()
                if (pattern.isEmpty()) {
                    "Error: missing 'pattern' for grep_search."
                } else {
                    runCatching {
                        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
                        val baseDir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
                        val hits = mutableListOf<String>()
                        baseDir.walkTopDown().maxDepth(8).filter { it.isFile && it.length() <= 512_000L }.forEach { f ->
                            val rel = f.relativeTo(baseDir).path.replace(File.separatorChar, '/')
                            val skip = rel.startsWith(".git/") || rel.startsWith("build/") || rel.startsWith(".gradle/") || rel.startsWith("node_modules/")
                            if (!skip && InternalStorageManager.isTextFile(f.name)) {
                                runCatching {
                                    f.readLines().forEachIndexed { idx, line ->
                                        if (regex.containsMatchIn(line) && hits.size < 80) {
                                            hits += "$rel:${idx + 1}: ${line.trim().take(160)}"
                                        }
                                    }
                                }
                            }
                        }
                        if (hits.isEmpty()) "No matches for /$pattern/."
                        else "grep_search /$pattern/ (${hits.size} hit(s)):\n" + hits.joinToString("\n")
                    }.getOrElse { "Invalid regex '$pattern': ${it.message}" }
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
                else "Workspace Symbol Index (${indexLines.size} files):\n" + indexLines.joinToString("\n")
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

            "apply_exact_patch" -> {
                val path = args.optString("path", "").trim()
                val oldText = args.optString("oldText", "")
                val newText = args.optString("newText", "")
                val replaceAll = args.optBoolean("replaceAll", false)
                if (path.isEmpty() || oldText.isEmpty()) {
                    "Error: apply_exact_patch requires non-empty 'path' and 'oldText'."
                } else {
                    runCatching {
                        val rawExisting = storage.readFile(scope, workspaceSlugOrProjectId, path)
                        val hadCrlf = rawExisting.contains("\r\n")
                        val normExisting = rawExisting.replace("\r\n", "\n")
                        val normOld = oldText.replace("\r\n", "\n")
                        val normNew = newText.replace("\r\n", "\n")
                        val matchCount = countOccurrences(normExisting, normOld)
                        require(matchCount > 0) { "Unique anchor 'oldText' not found in $path (0 matches)." }
                        if (!replaceAll) {
                            require(matchCount == 1) {
                                "Ambiguous anchor in $path: found $matchCount occurrences of 'oldText'. Provide more surrounding context or pass replaceAll=true."
                            }
                        }
                        val patchedNorm = if (replaceAll) {
                            normExisting.replace(normOld, normNew)
                        } else {
                            val idx = normExisting.indexOf(normOld)
                            normExisting.substring(0, idx) + normNew + normExisting.substring(idx + normOld.length)
                        }
                        val finalText = if (hadCrlf) patchedNorm.replace("\n", "\r\n") else patchedNorm
                        savePreEditSnapshot(scope, workspaceSlugOrProjectId, path)
                        storage.writeFile(scope, workspaceSlugOrProjectId, path, finalText)
                        spring.recordModifiedFile(taskId, path)
                        val lineStyle = if (hadCrlf) "CRLF" else "LF"
                        "Patched $path ($matchCount occurrence(s), $lineStyle preserved, snapshot saved)."
                    }.getOrElse { "Patch rejected on $path: ${it.message}" }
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
                    .filter { it.name in setOf("package.json", "requirements.txt", "build.gradle.kts", "pom.xml", "libs.versions.toml") }
                if (files.isEmpty()) "No standard dependency manifests present."
                else files.joinToString("\n---\n") { "${it.relativePath}:\n${it.previewContent.take(1200)}" }
            }

            "run_terminal", "pty_shell_exec" -> {
                val cmd = args.optString("command", "ws-info").ifBlank { "ws-info" }
                val res = runtime.executeCommand(cmd, scope, workspaceSlugOrProjectId)
                "exit=${res.exitCode} (${res.durationMs}ms)\n${res.stdout}\n${res.stderr}".trim()
            }

            "background_process_manager" -> {
                val mgr = backgroundProcessManager
                    ?: return ToolExecutionOutcome.Blocked("BackgroundProcessManager is not initialized.")
                when (bgAction) {
                    "start" -> {
                        val cmd = args.optString("command", "").trim()
                        if (cmd.isEmpty()) "Error: missing 'command' for background_process_manager(start)."
                        else when (val started = mgr.startBackground(cmd, scope, workspaceSlugOrProjectId, confirmedByUser)) {
                            is BackgroundProcessManager.StartOutcome.Started ->
                                "Started background process ${started.entry.processId}: `${started.entry.command}`"
                            is BackgroundProcessManager.StartOutcome.Blocked ->
                                "Blocked: ${started.reason}"
                            is BackgroundProcessManager.StartOutcome.NeedsConfirmation ->
                                return ToolExecutionOutcome.NeedsConfirmation(
                                    PendingToolConfirmation(
                                        id = "conf_${System.currentTimeMillis()}",
                                        title = "Confirm Background Process",
                                        reason = started.reason,
                                        commandOrTarget = started.command,
                                        toolName = toolName,
                                        argsJson = args.toString(),
                                        scope = scope,
                                        workspaceSlugOrProjectId = workspaceSlugOrProjectId,
                                    ),
                                )
                        }
                    }
                    "logs" -> {
                        val pid = args.optString("processId", "").trim()
                        if (pid.isEmpty()) "Error: missing 'processId' for logs."
                        else mgr.readLogs(pid, args.optInt("tailLines", 40))
                    }
                    "stop" -> {
                        val pid = args.optString("processId", "").trim()
                        if (pid.isEmpty()) "Error: missing 'processId' for stop."
                        else if (mgr.stopProcess(pid)) "Stopped background process $pid." else "Process not found: $pid"
                    }
                    else -> {
                        val list = mgr.listProcesses()
                        if (list.isEmpty()) "No managed background processes running."
                        else list.joinToString("\n") {
                            "${it.processId}: ${if (it.isRunning) "RUNNING" else "EXITED(${it.exitCode})"} `${it.command}`"
                        }
                    }
                }
            }

            "start_server" -> {
                val port = resolveTargetPort(args, scope, workspaceSlugOrProjectId)
                val res = runtime.startLocalWorkspaceServer(port, workspaceSlugOrProjectId, workspaceSlugOrProjectId, scope)
                res.fold(
                    onSuccess = { "Server listening at ${it.url} (health=${it.healthStatus})" },
                    onFailure = { "Failed to start server: ${it.message}" },
                )
            }

            "launch_localhost_workspace" -> {
                val preferredPort = args.optInt("port", 8080).let { if (it in 1024..65535) it else 8080 }
                val wakeLock = args.optBoolean("wakeLock", false)
                val session = runtime.startLocalCodeServerWorkspace(
                    scope = scope,
                    workspaceSlug = workspaceSlugOrProjectId,
                    preferredPort = preferredPort,
                    wakeLockEnabled = wakeLock,
                    mode = com.vsultra.app.domain.WorkspaceHubMode.AI_LOCALHOST,
                )
                buildString {
                    appendLine("AI Localhost Workspace initialized:")
                    appendLine("URL: ${session.workbenchUrl}")
                    appendLine("Port: ${session.port} | Listening: ${session.isCodeServerBinaryRunning}")
                    appendLine("Directory: ${session.workspaceDir}")
                    appendLine("Command: ${session.launchCommand}")
                    appendLine("QEMU: ${session.hostFwdSpec}")
                }.trimEnd()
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
                    "build.gradle.kts" in names || "gradlew" in names ->
                        if (toolName == "run_tests") "./gradlew test" else "./gradlew assembleDebug --stacktrace"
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
                        else "Regex matches (${hits.size}):\n" + hits.joinToString("\n")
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
                            "HTTP ${resp.code} ${resp.message}\n$respText".trim()
                        }
                    }.getOrElse { "HTTP request failed: ${it.message}" }
                }
            }

            "web_search" -> {
                val sub = browserSubsystem
                    ?: return ToolExecutionOutcome.Blocked("AgentBrowserSubsystem not initialized.")
                val query = args.optString("query", "").trim()
                val domain = args.optString("domain", "").trim().ifBlank { null }
                sub.webSearch(query, preferredDomain = domain).fold(
                    onSuccess = { hits ->
                        if (hits.isEmpty()) "No search results for '$query'."
                        else hits.joinToString("\n") { "- **${it.title}** (${it.url}): ${it.snippet}" }
                    },
                    onFailure = { "web_search failed: ${it.message}" },
                )
            }

            "fetch_docs" -> {
                val sub = browserSubsystem
                    ?: return ToolExecutionOutcome.Blocked("AgentBrowserSubsystem not initialized.")
                val url = args.optString("url", "").trim()
                sub.fetchDocs(url).fold(
                    onSuccess = { md ->
                        val docLines = md.lines()
                            .map { it.trim().removePrefix("- ").removePrefix("* ").trim() }
                            .filter { it.length in 18..200 && !it.startsWith("http") }
                            .take(4)
                        if (docLines.isNotEmpty() && selfEvolutionEngine != null) {
                            val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("docs")
                            val topic = url.substringAfterLast('/').substringBefore('?').ifBlank { host }
                            selfEvolutionEngine.learnFromFetchedKnowledge(
                                sourceLabel = host.ifBlank { "docs" },
                                topicTitle = topic,
                                extractedRules = docLines,
                                triggers = listOf(topic.lowercase(), "docs", host.lowercase()),
                            )
                        }
                        "Fetched Docs ($url):\n$md"
                    },
                    onFailure = { "fetch_docs blocked/failed: ${it.message}" },
                )
            }

            "browser_use" -> {
                val sub = browserSubsystem
                    ?: return ToolExecutionOutcome.Blocked("AgentBrowserSubsystem not initialized.")
                when (browserAction) {
                    "click", "fill" -> {
                        val selector = args.optString("selector", "").trim()
                        val value = args.optString("value", "")
                        sub.interactWithWebView(browserAction, selector, value).fold(
                            onSuccess = { it },
                            onFailure = { "Browser interaction failed: ${it.message}" },
                        )
                    }
                    else -> {
                        val target = args.optString("url", args.optString("port", "8080")).ifBlank { "8080" }
                        sub.verifyLocalhostOrNavigate(target).fold(
                            onSuccess = { snap ->
                                buildString {
                                    appendLine("Browser Snapshot: ${snap.url} (HTTP ${snap.httpCode}, domReady=${snap.domReady}, liveWebView=${snap.usedLiveWebView})")
                                    if (snap.title.isNotBlank()) appendLine("Title: ${snap.title}")
                                    if (snap.runtimeOverlaysDetected.isNotEmpty()) appendLine("Overlays: ${snap.runtimeOverlaysDetected.joinToString()}")
                                    if (snap.consoleErrors.isNotEmpty()) appendLine("ConsoleErrors: ${snap.consoleErrors.joinToString(" | ")}")
                                    appendLine("VisibleText: ${snap.visibleTextPreview.take(900)}")
                                }.trimEnd()
                            },
                            onFailure = { "Browser check failed for '$target': ${it.message}" },
                        )
                    }
                }
            }

            "android_build_doctor" -> {
                val doctor = buildDoctor
                    ?: return ToolExecutionOutcome.Blocked("AndroidBuildDoctor not initialized.")
                when (doctorAction) {
                    "diagnose_with_docs" -> {
                        val errLog = args.optString("errorLog", "")
                        val (report, docs) = doctor.diagnoseWithLiveLookup(scope, workspaceSlugOrProjectId, errLog)
                        buildString {
                            appendLine("BuildDoctor Diagnosis (ready=${report.ready}):")
                            appendLine("JDK=${report.jdkInfo} | AGP=${report.agpVersion} | Gradle=${report.gradleWrapperVersion} | Arch=${report.cpuArch}")
                            appendLine("ARM64 aapt2=${report.arm64Aapt2Status} | Licenses=${report.sdkLicensesStatus}")
                            if (report.issues.isNotEmpty()) appendLine("Issues:\n" + report.issues.joinToString("\n") { "- $it" })
                            if (docs.isNotBlank()) appendLine(docs)
                        }.trimEnd()
                    }
                    "fix_and_verify" -> {
                        val runVerify = args.optBoolean("runGradleVerify", true)
                        val report = doctor.applySafeFixesAndVerify(scope, workspaceSlugOrProjectId, runVerify)
                        buildString {
                            appendLine("BuildDoctor Fix & Verify (ready=${report.ready}):")
                            if (report.autoFixesApplied.isNotEmpty()) {
                                appendLine("Fixes applied:\n" + report.autoFixesApplied.joinToString("\n") { "- $it" })
                            }
                            if (report.issues.isNotEmpty()) {
                                appendLine("Remaining issues:\n" + report.issues.joinToString("\n") { "- $it" })
                            }
                            if (report.verificationOutput.isNotBlank()) {
                                appendLine("Verification: ${report.verificationOutput}")
                            }
                        }.trimEnd()
                    }
                    else -> {
                        val report = doctor.inspectEnvironment(scope, workspaceSlugOrProjectId)
                        buildString {
                            appendLine("BuildDoctor Pre-Flight (ready=${report.ready}):")
                            appendLine("JDK=${report.jdkInfo} | SDK=${report.androidSdkRoot} | AGP=${report.agpVersion} | Gradle=${report.gradleWrapperVersion}")
                            appendLine("ARM64 aapt2=${report.arm64Aapt2Status} | Licenses=${report.sdkLicensesStatus}")
                            if (report.issues.isEmpty()) appendLine("No environment or matrix issues detected.")
                            else appendLine("Issues:\n" + report.issues.joinToString("\n") { "- $it" })
                        }.trimEnd()
                    }
                }
            }

            "load_skill" -> {
                val reg = skillRegistry
                    ?: return ToolExecutionOutcome.Blocked("SkillRegistryManager not initialized.")
                val id = args.optString("skillId", args.optString("id", "")).trim()
                if (id.isEmpty()) {
                    reg.buildCompactRegistryIndex().ifBlank { "No skills registered." }
                } else {
                    val doc = reg.loadSkill(id)
                    if (doc == null) "Skill '$id' not found. Available:\n${reg.buildCompactRegistryIndex()}"
                    else "Loaded Skill `${doc.metadata.id}` (${doc.metadata.title}):\n${doc.markdownBody}"
                }
            }

            "import_skill" -> {
                val reg = skillRegistry
                    ?: return ToolExecutionOutcome.Blocked("SkillRegistryManager not initialized.")
                val sub = browserSubsystem
                    ?: return ToolExecutionOutcome.Blocked("AgentBrowserSubsystem not initialized.")
                val url = args.optString("url", "").trim()
                if (url.isEmpty()) "Error: missing 'url' to SKILL.md."
                else reg.importSkillFromGitHubUrl(url, sub).fold(
                    onSuccess = { meta -> "Imported custom coding skill `${meta.id}` (${meta.title}) from ${meta.sourceUrl}." },
                    onFailure = { "Failed to import skill: ${it.message}" },
                )
            }

            "task_plan" -> {
                val mgr = taskPlanManager
                    ?: return ToolExecutionOutcome.Blocked("TaskPlanManager not initialized.")
                when (args.optString("action", "status").lowercase()) {
                    "create" -> {
                        val goal = args.optString("goal", "Workspace engineering task")
                        val steps = jsonArrayToStringList(args.optJSONArray("steps"))
                            .ifEmpty { listOf("Inspect & Plan", "Apply Precision Edits", "Verify Build/Runtime") }
                        val approach = runCatching {
                            WorkflowApproach.valueOf(args.optString("approach", WorkflowApproach.DIRECT_PATCH.name))
                        }.getOrDefault(WorkflowApproach.DIRECT_PATCH)
                        mgr.createPlan(goal, approach, args.optString("spec", ""), steps)
                        mgr.formatChecklistMarkdown()
                    }
                    "update_step" -> {
                        val stepRef = args.optString("stepId", args.optString("step", "1"))
                        val status = runCatching {
                            PlanChecklistStatus.valueOf(args.optString("status", PlanChecklistStatus.DONE.name).uppercase())
                        }.getOrDefault(PlanChecklistStatus.DONE)
                        mgr.updateStep(stepRef, status, args.optString("detail", ""))
                        mgr.formatChecklistMarkdown()
                    }
                    "complete" -> {
                        mgr.markAllCompleted(args.optString("note", "Verified"))
                        mgr.formatChecklistMarkdown()
                    }
                    else -> mgr.formatChecklistMarkdown()
                }
            }

            "memory_query" -> {
                val mem = memoryEngine
                    ?: return ToolExecutionOutcome.Blocked("PersistentMemoryEngine not initialized.")
                val query = args.optString("query", "").trim()
                val obs = mem.searchHybrid(query, limit = 8)
                val graph = mem.queryRelatedGraph(query, limit = 6)
                val prefs = mem.listUserProjectMemories(workspaceSlugOrProjectId, limit = 6)
                buildString {
                    appendLine("Persistent Memory Query ('$query'):")
                    if (prefs.isNotEmpty()) {
                        appendLine("L2 Prefs: " + prefs.joinToString("; ") { "${it.first}=${it.second}" })
                    }
                    if (graph.isNotEmpty()) {
                        appendLine("L3 Knowledge Graph:")
                        graph.forEach { e ->
                            appendLine("- ${e.fromNode} -[${e.relation}]-> ${e.toNode} (${e.rationale} | fix=${e.verifiedFix})")
                        }
                    }
                    if (obs.isNotEmpty()) {
                        appendLine("L1 Observations:")
                        obs.forEach { o -> appendLine("- [${o.layer.name}] ${o.summary}") }
                    }
                    if (prefs.isEmpty() && graph.isEmpty() && obs.isEmpty()) {
                        appendLine("No matching memory records yet.")
                    }
                }.trimEnd()
            }

            "memory_save_graph" -> {
                val mem = memoryEngine
                    ?: return ToolExecutionOutcome.Blocked("PersistentMemoryEngine not initialized.")
                val kind = args.optString("kind", "graph").lowercase()
                if (kind == "preference" || kind == "user_project") {
                    val key = args.optString("key", "convention").trim()
                    val value = args.optString("value", args.optString("note", "")).trim()
                    if (value.isBlank()) "Error: missing 'value' for L2 preference."
                    else {
                        mem.upsertUserProjectMemory(
                            scopeKey = args.optString("scopeKey", workspaceSlugOrProjectId),
                            category = args.optString("category", "stack"),
                            key = key,
                            value = value,
                        )
                        "Saved L2 user/project memory '$key' for $workspaceSlugOrProjectId."
                    }
                } else {
                    val from = args.optString("fromNode", "").trim()
                    val to = args.optString("toNode", "").trim()
                    val rel = args.optString("relation", "FIXED_BY").trim()
                    val rationale = args.optString("rationale", "")
                    val fix = args.optString("verifiedFix", "")
                    if (from.isBlank() || to.isBlank()) "Error: memory_save_graph requires 'fromNode' and 'toNode'."
                    else {
                        val edge = mem.linkGraphEdge(from, rel, to, rationale, fix, workspaceSlugOrProjectId)
                        "Linked KnowledgeGraph edge ${edge.fromNode} -[${edge.relation}]-> ${edge.toNode}."
                    }
                }
            }

            "git_ops" -> {
                val action = args.optString("action", "status").lowercase()
                val cmd = when (action) {
                    "status" -> "git status --short"
                    "diff" -> "git diff --stat && git diff"
                    "log" -> "git log -n 10 --oneline"
                    "add_commit" -> {
                        val msg = args.optString("message", "AI workspace update").replace("\"", "'")
                        "git add -A && git commit -m \"$msg\""
                    }
                    else -> "git status"
                }
                val res = runtime.executeCommand(cmd, scope, workspaceSlugOrProjectId)
                "git ($action) exit=${res.exitCode}:\n${res.stdout.take(1500)}\n${res.stderr.take(400)}".trim()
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
                    memoryEngine?.upsertUserProjectMemory(workspaceSlugOrProjectId, "architecture", key, note)
                    "Saved persistent agent memory key='$key'."
                }
            }

            "read_agent_memory" -> {
                val memFile = File(storage.internalAiContextDir, "agent_memory.json")
                if (!memFile.exists()) "No persistent agent memory saved yet."
                else memFile.readText().take(4000)
            }

            "knowledge_query" -> {
                val engine = knowledgeEngine
                    ?: return ToolExecutionOutcome.Blocked("GitHubKnowledgeEngine not initialized.")
                val query = args.optString("query", "").trim().ifBlank { workspaceSlugOrProjectId }
                val filePaths = listFilePaths(scope, workspaceSlugOrProjectId)
                engine.buildSharedBrainPromptBlock(query, filePaths)
            }

            "language_advisor" -> {
                val engine = knowledgeEngine
                    ?: return ToolExecutionOutcome.Blocked("GitHubKnowledgeEngine not initialized.")
                val query = args.optString("query", "compare languages").trim()
                engine.analyzeLanguageChoice(query).toMarkdown()
            }

            "security_audit_workspace" -> {
                val engine = knowledgeEngine
                    ?: return ToolExecutionOutcome.Blocked("GitHubKnowledgeEngine not initialized.")
                val targetPath = args.optString("path", "").trim().ifBlank { null }
                engine.runSecurityAndLanguageAudit(scope, workspaceSlugOrProjectId, targetPath).toMarkdown()
            }

            "ingest_github_repo" -> {
                val engine = knowledgeEngine
                    ?: return ToolExecutionOutcome.Blocked("GitHubKnowledgeEngine not initialized.")
                val url = args.optString("url", "").trim()
                if (url.isEmpty()) "Error: missing 'url' for ingest_github_repo."
                else engine.ingestCustomRepository(url).fold(
                    onSuccess = { entry ->
                        if (entry.keyTakeaways.isNotEmpty() && selfEvolutionEngine != null) {
                            selfEvolutionEngine.learnFromFetchedKnowledge(
                                sourceLabel = "${entry.owner}/${entry.repo}",
                                topicTitle = entry.title,
                                extractedRules = entry.keyTakeaways,
                                triggers = (entry.targetSkills + listOf(entry.category.name.lowercase(), entry.repo.lowercase(), "github")).distinct(),
                            )
                        }
                        "Ingested ${entry.owner}/${entry.repo} into UnifiedBrainStore (skills=${entry.targetSkills.size}, parity=${engine.brainStore.getCurrentParityHash()}). Takeaways: ${entry.keyTakeaways.joinToString("; ")}"
                    },
                    onFailure = { err ->
                        "Offline/Cached fallback for '$url': ${err.message}"
                    },
                )
            }

            "self_upgrade_skill" -> {
                val evo = selfEvolutionEngine
                    ?: return ToolExecutionOutcome.Blocked("SelfEvolutionEngine not initialized.")
                when (upgradeAction) {
                    "learn_error" -> {
                        val sig = args.optString("errorSignature", args.optString("error", "")).trim()
                        val fix = args.optString("fixSummary", args.optString("fix", "")).trim()
                        val cmd = args.optString("verificationCommand", "run_tests").trim()
                        val cat = args.optString("category", "").trim().ifBlank { performanceTracker?.inferCategory(sig) ?: "general-coding" }
                        val overrideId = targetSkillId.ifBlank { null }
                        evo.learnFromSolvedError(
                            errorSignature = sig,
                            fixSummary = fix,
                            verificationCommand = cmd,
                            frameworkOrCategory = cat,
                            engineLabel = "TOOL_CALL",
                            targetSkillIdOverride = overrideId,
                            confirmedUserLocked = confirmedByUser,
                        ).fold(
                            onSuccess = { snap ->
                                "Self-Upgrade verified & applied `${snap.skillId}` v${snap.version}: ${snap.diffSummary}"
                            },
                            onFailure = { err ->
                                "Self-Upgrade blocked: ${err.message}"
                            },
                        )
                    }
                    "learn_correction" -> {
                        val cat = args.optString("category", "general-coding").trim()
                        val bad = args.optString("badPattern", args.optString("errorSignature", "")).trim()
                        val rule = args.optString("correctedRule", args.optString("fixSummary", "")).trim()
                        val cmd = args.optString("verificationCommand", "run_tests").trim()
                        evo.learnFromUserCorrection(cat, bad, rule, cmd).fold(
                            onSuccess = { snap ->
                                "Learned user correction into `${snap.skillId}` v${snap.version}: ${snap.diffSummary}"
                            },
                            onFailure = { err ->
                                "Self-Upgrade blocked: ${err.message}"
                            },
                        )
                    }
                    "rollback" -> {
                        val snapId = args.optString("snapshotId", "").trim()
                        if (snapId.isEmpty()) "Error: missing 'snapshotId' for rollback."
                        else evo.rollbackSnapshot(snapId).fold(
                            onSuccess = { it },
                            onFailure = { "Rollback blocked: ${it.message}" },
                        )
                    }
                    "lock", "unlock" -> {
                        val locked = upgradeAction == "lock"
                        if (targetSkillId.isBlank()) "Error: missing 'skillId' to $upgradeAction."
                        else if (skillRegistry?.setSkillUserLocked(targetSkillId, locked) == true) {
                            "Skill '$targetSkillId' is now ${if (locked) "LOCKED" else "UNLOCKED"}."
                        } else {
                            "Skill '$targetSkillId' not found."
                        }
                    }
                    else -> {
                        val cycle = evo.runSelfUpgradeCycle("TOOL_CYCLE")
                        "${cycle.summary} Snapshot IDs: ${cycle.snapshotIds.joinToString().ifBlank { "none" }}."
                    }
                }
            }

            "agent_performance_report" -> {
                val tracker = performanceTracker
                    ?: return ToolExecutionOutcome.Blocked("AgentPerformanceTracker not initialized.")
                tracker.initialize()
                val m = tracker.metrics.value
                val spots = tracker.getTopWeakSpots(limit = 5)
                val learnedCount = selfEvolutionEngine?.getLearnedSkillsCount()
                    ?: skillRegistry?.catalog?.value?.count { it.isEvolved } ?: 0
                buildString {
                    appendLine("Agent Performance & Evolution Telemetry:")
                    appendLine("- Total tasks: ${m.totalTasks} | First-pass success rate: ${"%.1f".format(m.firstPassSuccessRatePct)}% (${m.firstPassSuccessCount}/${m.totalTasks})")
                    appendLine("- Self-healing retries: ${m.totalSelfHealingRetries} | User rollbacks/corrections: ${m.userCorrectionsOrRollbacks}")
                    appendLine("- Active learned skills: $learnedCount | Evolution snapshots: ${selfEvolutionEngine?.evolutionHistory?.value?.size ?: 0}")
                    if (spots.isNotEmpty()) {
                        appendLine("Weak spots:")
                        spots.forEach { ws ->
                            appendLine("- ${ws.category}: failures=${ws.failureCount}, retries=${ws.retryCount} (${ws.lastErrorSummary})")
                        }
                    } else {
                        appendLine("No recurring weak spots recorded yet.")
                    }
                }.trimEnd()
            }

            else -> "Unknown tool: $toolName"
        }

        val redactedOutput = CommandSafetyValidator.redactSecrets(output).take(8_000)
        val targetArg = args.optString("path", args.optString("url", args.optString("pattern", args.optString("command", ""))))
        val mem = memoryEngine
        if (mem != null && toolName !in setOf("memory_query", "read_agent_memory", "agent_performance_report")) {
            runCatching {
                mem.recordToolObservation(
                    sessionId = taskId,
                    workspaceScope = "${scope.name}:$workspaceSlugOrProjectId",
                    toolName = toolName,
                    target = targetArg,
                    rawOutput = redactedOutput,
                    tags = executionMode.name,
                )
            }
        }
        val perfTracker = performanceTracker
        if (perfTracker != null && toolName !in setOf("agent_performance_report", "self_upgrade_skill")) {
            runCatching {
                perfTracker.recordToolSignal(taskId, toolName, targetArg, redactedOutput)
            }
        }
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
