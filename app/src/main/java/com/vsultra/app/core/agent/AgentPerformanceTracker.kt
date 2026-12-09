package com.vsultra.app.core.agent

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentPerformanceMetrics
import com.vsultra.app.domain.EngineOrigin
import com.vsultra.app.domain.TaskPerformanceRecord
import com.vsultra.app.domain.WeakSpotMetric
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Anonymous local telemetry & weak-spot tracker (`AgentPerformanceTracker`).
 * Tracks first-pass compile/test success rate, self-healing retries, user rollbacks/corrections,
 * and recurring framework/language weak spots inside `internal/ai-context/evolution/` off the main thread.
 */
class AgentPerformanceTracker(
    private val storage: InternalStorageManager,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val evolutionDir: File by lazy {
        File(storage.internalAiContextDir, "evolution").apply { mkdirs() }
    }
    private val metricsFile: File by lazy { File(evolutionDir, "performance_metrics.json") }
    private val lock = Any()

    private val _metrics = MutableStateFlow(AgentPerformanceMetrics())
    val metrics: StateFlow<AgentPerformanceMetrics> = _metrics.asStateFlow()

    private val taskRetriesInFlight = ConcurrentHashMap<String, Int>()
    private val taskErrorsInFlight = ConcurrentHashMap<String, String>()
    private val taskRollbacksInFlight = ConcurrentHashMap<String, Int>()

    suspend fun initialize(): AgentPerformanceMetrics = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (metricsFile.exists() && metricsFile.length() > 2L) {
                runCatching {
                    val loaded = json.decodeFromString<AgentPerformanceMetrics>(metricsFile.readText())
                    _metrics.value = loaded
                }
            }
            _metrics.value
        }
    }

    suspend fun recordToolSignal(
        taskId: String,
        toolName: String,
        target: String,
        output: String,
    ) = withContext(Dispatchers.IO) {
        val cleanOut = CommandSafetyValidator.redactSecrets(output)
        if (toolName == "rollback_last_edit") {
            taskRollbacksInFlight.merge(taskId, 1, Int::plus)
            recordUserCorrectionLocked(
                category = inferCategory("$target $cleanOut"),
                summary = "User/Agent rollback on $target: ${cleanOut.take(160)}",
            )
            return@withContext
        }

        val detectedError = extractErrorSignature(cleanOut)
        if (detectedError != null) {
            taskRetriesInFlight.merge(taskId, 1, Int::plus)
            taskErrorsInFlight[taskId] = detectedError
        }
    }

    suspend fun recordTaskOutcome(
        taskId: String,
        engineOrigin: EngineOrigin,
        prompt: String,
        succeeded: Boolean,
        explicitErrorSignature: String = "",
        appliedSkillIds: List<String> = emptyList(),
        categoryOverride: String? = null,
    ): AgentPerformanceMetrics = withContext(Dispatchers.IO) {
        val inFlightRetries = taskRetriesInFlight.remove(taskId) ?: 0
        val inFlightRollbacks = taskRollbacksInFlight.remove(taskId) ?: 0
        val inFlightError = taskErrorsInFlight.remove(taskId).orEmpty()
        val effectiveError = CommandSafetyValidator.redactSecrets(
            explicitErrorSignature.ifBlank { inFlightError },
        ).take(220)
        val firstPass = succeeded && inFlightRetries == 0 && inFlightRollbacks == 0 && effectiveError.isBlank()
        val category = categoryOverride ?: inferCategory("$prompt $effectiveError")

        synchronized(lock) {
            loadIfNeededLocked()
            val prev = _metrics.value
            val total = prev.totalTasks + 1
            val firstPassCount = prev.firstPassSuccessCount + if (firstPass) 1 else 0
            val rate = ((firstPassCount * 100f) / total.toFloat())
            val newRetries = prev.totalSelfHealingRetries + inFlightRetries
            val newRollbacks = prev.userCorrectionsOrRollbacks + inFlightRollbacks

            val record = TaskPerformanceRecord(
                id = "perf_${System.nanoTime()}",
                taskId = taskId,
                engineOrigin = engineOrigin,
                category = category,
                promptSummary = CommandSafetyValidator.redactSecrets(prompt).take(120),
                succeededFirstPass = firstPass,
                retryCount = inFlightRetries,
                rollbackCount = inFlightRollbacks,
                errorSignature = effectiveError,
                appliedSkillIds = appliedSkillIds.distinct(),
            )

            val updatedWeakSpots = prev.weakSpots.toMutableList()
            if (!firstPass || effectiveError.isNotBlank()) {
                val spotKey = buildWeakSpotKey(category, effectiveError)
                val idx = updatedWeakSpots.indexOfFirst { it.key == spotKey }
                val existing = if (idx >= 0) updatedWeakSpots[idx] else null
                val nextSpot = WeakSpotMetric(
                    key = spotKey,
                    category = category,
                    failureCount = (existing?.failureCount ?: 0) + if (!succeeded || effectiveError.isNotBlank()) 1 else 0,
                    retryCount = (existing?.retryCount ?: 0) + maxOf(inFlightRetries, if (!firstPass) 1 else 0),
                    lastErrorSummary = effectiveError.ifBlank { prompt.take(140) },
                    lastSeenAt = System.currentTimeMillis(),
                )
                if (idx >= 0) updatedWeakSpots[idx] = nextSpot else updatedWeakSpots.add(0, nextSpot)
            }

            val next = prev.copy(
                totalTasks = total,
                firstPassSuccessCount = firstPassCount,
                firstPassSuccessRatePct = rate,
                totalSelfHealingRetries = newRetries,
                userCorrectionsOrRollbacks = newRollbacks,
                weakSpots = updatedWeakSpots
                    .sortedByDescending { it.failureCount * 2 + it.retryCount }
                    .take(24),
                recentTasks = (listOf(record) + prev.recentTasks).take(60),
                updatedAt = System.currentTimeMillis(),
            )
            persistMetricsLocked(next)
            next
        }
    }

    suspend fun recordUserCorrection(
        category: String,
        summary: String,
    ): AgentPerformanceMetrics = withContext(Dispatchers.IO) {
        synchronized(lock) {
            recordUserCorrectionLocked(category, summary)
        }
    }

    fun getTopWeakSpots(limit: Int = 5): List<WeakSpotMetric> =
        _metrics.value.weakSpots.take(limit)

    fun extractErrorSignature(output: String): String? {
        if (output.isBlank()) return null
        val lower = output.lowercase()
        val errorLines = output.lines().filter { line ->
            val l = line.lowercase()
            l.contains("error:") ||
                l.contains("exception") ||
                l.contains("failure:") ||
                l.contains("unresolved reference") ||
                l.contains("exit=") && !l.contains("exit=0") ||
                l.contains("exitcode=") && !l.contains("exitcode=0") ||
                l.contains("exit code") && !l.contains("exit code 0") && !l.contains("exit code: 0") ||
                l.contains("cwe-") ||
                l.contains("ambiguous anchor") ||
                l.contains("failed to compile") ||
                l.contains("minimum supported gradle version") ||
                l.contains("aapt2") && l.contains("missing")
        }
        val best = errorLines.firstOrNull()?.trim()
        if (!best.isNullOrBlank()) return best.take(200)
        if (lower.contains("failed") && !lower.contains("0 failed")) {
            return output.lines().firstOrNull { it.contains("fail", ignoreCase = true) }?.trim()?.take(200)
        }
        return null
    }

    fun inferCategory(text: String): String {
        val l = text.lowercase()
        return when {
            l.contains("gradle") || l.contains("agp") || l.contains("aapt2") || l.contains("sdk") -> "gradle-android"
            l.contains("kotlin") || l.contains("compose") || l.contains("viewmodel") || l.contains(".kt") -> "kotlin-compose"
            l.contains("vscode") || l.contains("code-server") || l.contains("github.dev") || l.contains("codespace") -> "vscode-runtime"
            l.contains("cwe-") || l.contains("security") || l.contains("xss") || l.contains("sql") -> "security-audit"
            l.contains("react") || l.contains("vite") || l.contains("typescript") || l.contains(".tsx") -> "web-ts-react"
            l.contains("python") || l.contains("fastapi") || l.contains("pytest") -> "python-fastapi"
            l.contains("rust") || l.contains("cargo") || l.contains("golang") -> "systems-native"
            else -> "general-coding"
        }
    }

    private fun recordUserCorrectionLocked(category: String, summary: String): AgentPerformanceMetrics {
        loadIfNeededLocked()
        val prev = _metrics.value
        val cleanSummary = CommandSafetyValidator.redactSecrets(summary).take(220)
        val spotKey = buildWeakSpotKey(category, cleanSummary)
        val updatedWeakSpots = prev.weakSpots.toMutableList()
        val idx = updatedWeakSpots.indexOfFirst { it.key == spotKey }
        val existing = if (idx >= 0) updatedWeakSpots[idx] else null
        val nextSpot = WeakSpotMetric(
            key = spotKey,
            category = category,
            failureCount = (existing?.failureCount ?: 0) + 1,
            retryCount = (existing?.retryCount ?: 0) + 1,
            lastErrorSummary = cleanSummary,
            lastSeenAt = System.currentTimeMillis(),
        )
        if (idx >= 0) updatedWeakSpots[idx] = nextSpot else updatedWeakSpots.add(0, nextSpot)

        val next = prev.copy(
            userCorrectionsOrRollbacks = prev.userCorrectionsOrRollbacks + 1,
            weakSpots = updatedWeakSpots.sortedByDescending { it.failureCount * 2 + it.retryCount }.take(24),
            updatedAt = System.currentTimeMillis(),
        )
        persistMetricsLocked(next)
        return next
    }

    private fun buildWeakSpotKey(category: String, summary: String): String {
        val sigToken = Regex("""[A-Za-z0-9_.-]{3,}""")
            .findAll(summary.lowercase())
            .map { it.value }
            .filterNot { it in setOf("error", "failed", "failure", "user", "agent", "the", "with", "for", "and") }
            .take(3)
            .joinToString("_")
            .ifBlank { "issue" }
        return "${storage.sanitizeSlug(category)}:$sigToken"
    }

    private fun loadIfNeededLocked() {
        if (_metrics.value.totalTasks == 0 && metricsFile.exists() && metricsFile.length() > 2L) {
            runCatching {
                _metrics.value = json.decodeFromString<AgentPerformanceMetrics>(metricsFile.readText())
            }
        }
    }

    private fun persistMetricsLocked(next: AgentPerformanceMetrics) {
        _metrics.value = next
        val tmp = File(evolutionDir, "${metricsFile.name}.tmp")
        tmp.writeText(json.encodeToString(next))
        if (!tmp.renameTo(metricsFile)) {
            metricsFile.writeText(json.encodeToString(next))
            tmp.delete()
        }
    }
}
