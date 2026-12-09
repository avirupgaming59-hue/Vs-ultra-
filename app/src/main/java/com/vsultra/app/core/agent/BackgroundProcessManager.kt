package com.vsultra.app.core.agent

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.BackgroundProcessEntry
import com.vsultra.app.domain.EnvironmentScope
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manages non-blocking background processes (Vite, Next.js, FastAPI, Gradle daemons) inside workspace scope
 * with async stdout/stderr draining, secret redaction, and clean shutdown.
 */
class BackgroundProcessManager(
    private val storage: InternalStorageManager,
) {
    private data class ManagedProcess(
        val id: String,
        val command: String,
        val workspaceSlug: String,
        val startedAt: Long,
        val process: Process,
        val logRing: ArrayDeque<String> = ArrayDeque(120),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processes = ConcurrentHashMap<String, ManagedProcess>()

    private val _processEntries = MutableStateFlow<List<BackgroundProcessEntry>>(emptyList())
    val processEntries: StateFlow<List<BackgroundProcessEntry>> = _processEntries.asStateFlow()

    sealed interface StartOutcome {
        data class Started(val entry: BackgroundProcessEntry) : StartOutcome
        data class NeedsConfirmation(val command: String, val reason: String) : StartOutcome
        data class Blocked(val reason: String) : StartOutcome
    }

    suspend fun startBackground(
        command: String,
        envScope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        confirmedByUser: Boolean = false,
    ): StartOutcome = withContext(Dispatchers.IO) {
        val cleanCmd = command.trim()
        val validation = CommandSafetyValidator.validate(cleanCmd)
        if (!validation.allowed) {
            return@withContext StartOutcome.Blocked(validation.reason)
        }
        if (validation.requiresConfirmation && !confirmedByUser) {
            return@withContext StartOutcome.NeedsConfirmation(cleanCmd, validation.reason)
        }

        val workDir = storage.baseDirFor(envScope, workspaceSlugOrProjectId)
        val started = runCatching {
            val pb = ProcessBuilder("/system/bin/sh", "-c", cleanCmd)
                .directory(workDir)
                .redirectErrorStream(true)
            val env = pb.environment()
            listOf("GOOGLE_API_KEY", "GEMINI_API_KEY", "GITHUB_TOKEN", "FIREBASE_TOKEN", "AWS_SECRET_ACCESS_KEY")
                .forEach { env.remove(it) }
            env["HOME"] = workDir.absolutePath
            pb.start()
        }.getOrElse { err ->
            return@withContext StartOutcome.Blocked("Failed to start background process: ${err.message ?: err::class.simpleName}")
        }

        val id = "bg_${System.currentTimeMillis().toString(36)}"
        val managed = ManagedProcess(
            id = id,
            command = CommandSafetyValidator.redactSecrets(cleanCmd),
            workspaceSlug = workspaceSlugOrProjectId,
            startedAt = System.currentTimeMillis(),
            process = started,
        )
        processes[id] = managed
        runCatching { started.outputStream.close() }

        scope.launch {
            runCatching {
                BufferedReader(InputStreamReader(started.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val safe = CommandSafetyValidator.redactSecrets(line ?: "")
                        synchronized(managed.logRing) {
                            if (managed.logRing.size >= 120) managed.logRing.removeFirst()
                            managed.logRing.addLast(safe)
                        }
                        publishSnapshot()
                    }
                }
            }
            runCatching { started.waitFor(2, TimeUnit.SECONDS) }
            publishSnapshot()
        }

        publishSnapshot()
        StartOutcome.Started(toEntry(managed))
    }

    fun listProcesses(): List<BackgroundProcessEntry> {
        publishSnapshot()
        return _processEntries.value
    }

    fun readLogs(processId: String, tailLines: Int = 40): String {
        val managed = processes[processId] ?: return "Unknown background process: $processId"
        val lines = synchronized(managed.logRing) { managed.logRing.toList().takeLast(tailLines) }
        val status = if (managed.process.isAlive) "RUNNING" else "EXITED(${runCatching { managed.process.exitValue() }.getOrNull()})"
        return if (lines.isEmpty()) {
            "[$processId $status] (no output yet)"
        } else {
            "[$processId $status]\n" + lines.joinToString("\n")
        }
    }

    fun stopProcess(processId: String): Boolean {
        val managed = processes[processId] ?: return false
        terminateProcessTree(managed.process)
        publishSnapshot()
        return true
    }

    fun stopAll() {
        processes.values.forEach { terminateProcessTree(it.process) }
        processes.clear()
        publishSnapshot()
    }

    private fun terminateProcessTree(proc: Process) {
        runCatching {
            proc.destroy()
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    private fun toEntry(m: ManagedProcess): BackgroundProcessEntry {
        val alive = m.process.isAlive
        val code = if (alive) null else runCatching { m.process.exitValue() }.getOrNull()
        val tail = synchronized(m.logRing) { m.logRing.takeLast(5).joinToString("\n") }
        return BackgroundProcessEntry(
            processId = m.id,
            command = m.command,
            workspaceSlug = m.workspaceSlug,
            isRunning = alive,
            exitCode = code,
            startedAt = m.startedAt,
            recentOutputTail = tail,
        )
    }

    private fun publishSnapshot() {
        _processEntries.value = processes.values.sortedByDescending { it.startedAt }.map { toEntry(it) }
    }
}
