package com.vsultra.app.core.knowledge

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.CodeAuditReport
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LanguageComparisonReport
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoKnowledgeCategory
import com.vsultra.app.domain.SeedRepoEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Top-level Unified GitHub Knowledge Ingestion & Shared AI Brain coordinator (`GitHubKnowledgeEngine`).
 * Guarantees 100% identical knowledge, skills, language philosophy, and multi-phase security/code auditing
 * across BOTH Online AI (`AiOrchestratorRouter` / Gemini / BYOK) and Offline AI (`AiAgentEngine.offlineDeterministicReply`).
 */
class GitHubKnowledgeEngine(
    val brainStore: UnifiedBrainStore,
    val crawler: GitHubRepoCrawler,
    val distiller: RepoKnowledgeDistiller,
    val auditor: LanguageAndSecurityAuditor,
    private val storage: InternalStorageManager,
) {
    suspend fun initialize(): Unit = withContext(Dispatchers.IO) {
        brainStore.ensureInitialized()
    }

    suspend fun syncSeedRepositories(maxRepos: Int = 20): BrainSyncOutcome = withContext(Dispatchers.IO) {
        brainStore.ensureInitialized()
        val targets = brainStore.repos.value.take(maxRepos)
        brainStore.setSyncing(true, "Syncing ${targets.size} seed repositories from GitHub...")

        val etags = brainStore.readEtagCache()
        var syncedLive = 0
        var cached304 = 0
        var offlineFallback = 0
        val failedRepos = mutableListOf<String>()

        try {
            for (entry in targets) {
                try {
                    brainStore.upsertRepoEntry(entry.copy(state = RepoIngestionState.FETCHING))
                    val res = crawlWithRetry(entry, cachedEtag = etags[entry.url].orEmpty())
                    res.onSuccess { bundle ->
                        if (bundle.newEtag.isNotBlank()) etags[entry.url] = bundle.newEtag
                        distiller.distillAndPersist(bundle)
                        if (bundle.notModified304) cached304++ else syncedLive++
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        offlineFallback++
                        failedRepos += "${entry.owner}/${entry.repo}"
                        val safeErr = CommandSafetyValidator.redactSecrets(err.message ?: "offline").take(60)
                        brainStore.upsertRepoEntry(
                            entry.copy(
                                state = RepoIngestionState.ERROR_USING_DISTILLED,
                                lastSyncNote = "Using pre-distilled offline cache ($safeErr)",
                            ),
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    offlineFallback++
                    failedRepos += "${entry.owner}/${entry.repo}"
                    val safeErr = CommandSafetyValidator.redactSecrets(t.message ?: "sync error").take(60)
                    brainStore.upsertRepoEntry(
                        entry.copy(
                            state = RepoIngestionState.ERROR_USING_DISTILLED,
                            lastSyncNote = "Partial sync failure ($safeErr)",
                        ),
                    )
                }
            }
        } finally {
            runCatching { brainStore.saveEtagCache(etags) }
            brainStore.setSyncing(false)
        }

        val status = brainStore.publishStatusSnapshot(
            "Sync finished: $syncedLive live, $cached304 cached (304), $offlineFallback offline fallback [Parity ${brainStore.getCurrentParityHash()}]",
        )
        BrainSyncOutcome(
            syncedLive = syncedLive,
            cachedNotModified = cached304,
            fallbackCount = offlineFallback,
            parityHash = status.onlineOfflineParityHash,
            failedRepos = failedRepos.toList(),
        )
    }

    private suspend fun crawlWithRetry(
        entry: SeedRepoEntry,
        cachedEtag: String,
        maxAttempts: Int = 3,
    ): Result<CrawledRepoBundle> {
        var lastResult: Result<CrawledRepoBundle> = Result.failure(IllegalStateException("Not attempted"))
        var backoffMs = 250L
        repeat(maxAttempts) { attempt ->
            val res = crawler.crawlRepository(entry, cachedEtag = cachedEtag)
            if (res.isSuccess) return res
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            lastResult = res
            val msg = err?.message.orEmpty()
            val nonRetryable = msg.contains("HTTP 404") || msg.contains("HTTP 403") || msg.contains("HTTP 401")
            if (nonRetryable || attempt == maxAttempts - 1) return res
            delay(backoffMs)
            backoffMs *= 3L
        }
        return lastResult
    }

    suspend fun ingestCustomRepository(rawGithubUrl: String): Result<SeedRepoEntry> = withContext(Dispatchers.IO) {
        brainStore.ensureInitialized()
        val parsed = crawler.parseGitHubOwnerAndRepo(rawGithubUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Enter a valid GitHub URL or owner/repo (e.g. https://github.com/owner/repo)."))
        val (owner, repo) = parsed
        val canonicalUrl = "https://github.com/$owner/$repo"
        val id = storage.sanitizeSlug("${owner}_$repo").replace('-', '_')
        val existing = brainStore.repos.value.firstOrNull { it.url.equals(canonicalUrl, ignoreCase = true) }

        val seed = existing ?: SeedRepoEntry(
            id = id,
            url = canonicalUrl,
            owner = owner,
            repo = repo,
            category = RepoKnowledgeCategory.SKILLS_HUB,
            title = "$owner/$repo",
            summary = "Custom GitHub repository ingested into UnifiedBrainStore.",
            keyTakeaways = listOf("Distilled from $canonicalUrl"),
            state = RepoIngestionState.FETCHING,
            isCustomAdded = true,
        )
        brainStore.upsertRepoEntry(seed.copy(state = RepoIngestionState.FETCHING))
        val etags = brainStore.readEtagCache()
        val crawled = crawlWithRetry(seed, cachedEtag = etags[canonicalUrl].orEmpty())
            .getOrElse { err ->
                if (err is CancellationException) throw err
                val safeErr = CommandSafetyValidator.redactSecrets(err.message ?: "network unavailable").take(70)
                val savedFallback = seed.copy(
                    state = RepoIngestionState.ERROR_USING_DISTILLED,
                    lastSyncedAt = System.currentTimeMillis(),
                    lastSyncNote = "Registered offline ($safeErr)",
                )
                brainStore.upsertRepoEntry(savedFallback)
                brainStore.publishStatusSnapshot()
                return@withContext Result.failure(err)
            }

        if (crawled.newEtag.isNotBlank()) {
            etags[canonicalUrl] = crawled.newEtag
            brainStore.saveEtagCache(etags)
        }
        val distilled = distiller.distillAndPersist(crawled)
        brainStore.publishStatusSnapshot()
        Result.success(distilled)
    }

    fun buildSharedBrainPromptBlock(
        query: String,
        workspaceFileNames: List<String>,
    ): String = brainStore.retrieveRelevantBrainContext(
        query = query,
        workspaceFiles = workspaceFileNames,
        maxPatterns = 3,
        maxRepos = 5,
        maxLanguages = 2,
    )

    fun analyzeLanguageChoice(query: String): LanguageComparisonReport =
        auditor.analyzeLanguageChoice(query)

    suspend fun runSecurityAndLanguageAudit(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        targetPath: String? = null,
    ): CodeAuditReport = auditor.auditWorkspace(scope, workspaceSlugOrProjectId, targetPath)
}

data class BrainSyncOutcome(
    val syncedLive: Int,
    val cachedNotModified: Int,
    val fallbackCount: Int,
    val parityHash: String,
    val failedRepos: List<String> = emptyList(),
)
