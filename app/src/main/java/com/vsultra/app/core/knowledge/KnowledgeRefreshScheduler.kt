package com.vsultra.app.core.knowledge

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import com.vsultra.app.core.agent.AgentPerformanceTracker
import com.vsultra.app.core.agent.AutonomousCodingAgent
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SelfEvolutionEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.RepoIngestionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Battery-friendly periodic background GitHub repository refresh scheduler using Android SDK `JobScheduler`
 * (`NETWORK_TYPE_UNMETERED` + device idle when available) and HTTP ETag `If-None-Match` (`304 Not Modified`)
 * caching so Offline AI stays synchronized with new community coding skills and security guidance.
 */
class KnowledgeRefreshScheduler(
    private val context: Context,
    private val knowledgeEngine: GitHubKnowledgeEngine,
    private val autonomousAgent: AutonomousCodingAgent? = null,
    private val selfEvolutionEngine: SelfEvolutionEngine? = null,
) {
    init {
        activeInstance = this
    }

    fun schedulePeriodicWifiIdleSync(intervalMillis: Long = DEFAULT_SYNC_INTERVAL_MS): Boolean = runCatching {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false
        val component = ComponentName(context, KnowledgeSyncJobService::class.java)
        val existing = scheduler.allPendingJobs.firstOrNull { it.id == JOB_ID_KNOWLEDGE_SYNC }
        if (existing != null) return true

        val jobInfo = JobInfo.Builder(JOB_ID_KNOWLEDGE_SYNC, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresDeviceIdle(true)
            .setPeriodic(intervalMillis.coerceAtLeast(15 * 60 * 1000L))
            .setPersisted(false)
            .build()
        scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)

    fun isOnUnmeteredWifi(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    fun isOnUnmeteredNetwork(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    fun isDeviceIdle(): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pm.isDeviceIdleMode || !pm.isInteractive
        } else {
            @Suppress("DEPRECATION")
            !pm.isScreenOn
        }
    }.getOrDefault(false)

    suspend fun runScheduledRefreshIfEligible(
        requireWifi: Boolean = true,
        requireIdle: Boolean = false,
        maxRepos: Int = 15,
    ): BrainSyncOutcome? = withContext(Dispatchers.IO) {
        if (requireWifi && !isOnUnmeteredWifi()) {
            autonomousAgent?.recordBackgroundSyncNote(
                "Background knowledge sync deferred: waiting for unmetered Wi-Fi.",
            )
            return@withContext null
        }
        if (requireIdle && !isDeviceIdle()) {
            autonomousAgent?.recordBackgroundSyncNote(
                "Background knowledge sync deferred: waiting for device idle.",
            )
            return@withContext null
        }

        val syncStartMs = System.currentTimeMillis()
        val outcome = knowledgeEngine.syncSeedRepositories(maxRepos = maxRepos)

        var distilledSkillsCount = 0
        if (outcome.syncedLive > 0 && selfEvolutionEngine != null) {
            val refreshedEntries = knowledgeEngine.brainStore.repos.value.filter {
                it.state == RepoIngestionState.DISTILLED &&
                    it.lastSyncedAt >= syncStartMs &&
                    it.keyTakeaways.isNotEmpty()
            }
            for (entry in refreshedEntries.take(3)) {
                val res = selfEvolutionEngine.learnFromFetchedKnowledge(
                    sourceLabel = "${entry.owner}/${entry.repo}",
                    topicTitle = entry.title,
                    extractedRules = entry.keyTakeaways,
                    triggers = (entry.targetSkills + listOf(entry.category.name.lowercase(), entry.repo.lowercase(), "github")).distinct(),
                )
                if (res.isSuccess) distilledSkillsCount++
            }
        }

        val note = "Auto-sync: ${outcome.syncedLive} live, ${outcome.cachedNotModified} ETag 304 cached, " +
            "${outcome.fallbackCount} offline fallback" +
            if (distilledSkillsCount > 0) " (+$distilledSkillsCount learned skill update(s))" else ""
        autonomousAgent?.recordBackgroundSyncNote(note)
        outcome
    }

    companion object {
        const val JOB_ID_KNOWLEDGE_SYNC = 49102
        const val DEFAULT_SYNC_INTERVAL_MS = 12L * 60L * 60L * 1000L

        @Volatile
        internal var activeInstance: KnowledgeRefreshScheduler? = null

        internal suspend fun runHeadlessSync(context: Context): BrainSyncOutcome? {
            activeInstance?.let { scheduler ->
                return scheduler.runScheduledRefreshIfEligible(requireWifi = false, maxRepos = 15)
            }
            val storage = InternalStorageManager(context)
            val memory = PersistentMemoryEngine(context, storage)
            val skills = SkillRegistryManager(storage, context)
            val brainStore = UnifiedBrainStore(context, storage, skills, memory)
            val github = GitHubService(context)
            val crawler = GitHubRepoCrawler(github)
            val distiller = RepoKnowledgeDistiller(brainStore)
            val auditor = LanguageAndSecurityAuditor(brainStore, storage)
            val engine = GitHubKnowledgeEngine(brainStore, crawler, distiller, auditor, storage)
            val tracker = AgentPerformanceTracker(storage).apply { initialize() }
            val evo = SelfEvolutionEngine(storage, skills, memory, tracker, brainStore).apply { initialize() }
            val scheduler = KnowledgeRefreshScheduler(context, engine, null, evo)
            return scheduler.runScheduledRefreshIfEligible(requireWifi = false, maxRepos = 15)
        }
    }
}

class KnowledgeSyncJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        runningJob = serviceScope.launch {
            try {
                KnowledgeRefreshScheduler.runHeadlessSync(applicationContext)
            } catch (_: CancellationException) {
                // Job cancelled by system constraints
            } catch (_: Throwable) {
                // Keep background refresh resilient and non-crashing
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        runningJob?.cancel()
        return true
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
