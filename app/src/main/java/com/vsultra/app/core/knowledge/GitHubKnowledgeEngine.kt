package com.vsultra.app.core.knowledge

import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.CodeAuditReport
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LanguageComparisonReport
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoKnowledgeCategory
import com.vsultra.app.domain.SeedRepoEntry
import kotlinx.coroutines.Dispatchers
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

        for (entry in targets) {
            brainStore.upsertRepoEntry(entry.copy(state = RepoIngestionState.FETCHING))
            val res = crawler.crawlRepository(entry, cachedEtag = etags[entry.url].orEmpty())
            res.onSuccess { bundle ->
                if (bundle.newEtag.isNotBlank()) etags[entry.url] = bundle.newEtag
                distiller.distillAndPersist(bundle)
                if (bundle.notModified304) cached304++ else syncedLive++
            }.onFailure { err ->
                offlineFallback++
                brainStore.upsertRepoEntry(
                    entry.copy(
                        state = RepoIngestionState.ERROR_USING_DISTILLED,
                        lastSyncNote = "Using pre-distilled offline cache (${err.message?.take(60) ?: "offline"})",
                    ),
                )
            }
        }

        brainStore.saveEtagCache(etags)
        brainStore.setSyncing(false)
        val status = brainStore.publishStatusSnapshot(
            "Sync finished: $syncedLive live, $cached304 cached (304), $offlineFallback offline fallback [Parity ${brainStore.getCurrentParityHash()}]",
        )
        BrainSyncOutcome(
            syncedLive = syncedLive,
            cachedNotModified = cached304,
            fallbackCount = offlineFallback,
            parityHash = status.onlineOfflineParityHash,
        )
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
        val crawled = crawler.crawlRepository(seed, cachedEtag = etags[canonicalUrl].orEmpty())
            .getOrElse { err ->
                val savedFallback = seed.copy(
                    state = RepoIngestionState.ERROR_USING_DISTILLED,
                    lastSyncedAt = System.currentTimeMillis(),
                    lastSyncNote = "Registered offline (${err.message?.take(70) ?: "network unavailable"})",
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
)
