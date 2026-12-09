package com.vsultra.app.core.knowledge

import android.content.Context
import com.vsultra.app.core.agent.PersistentMemoryEngine
import com.vsultra.app.core.agent.SkillRegistryManager
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AuditRuleDefinition
import com.vsultra.app.domain.BrainSyncStatus
import com.vsultra.app.domain.CodingSkillDocument
import com.vsultra.app.domain.LanguageProfile
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoPatternCard
import com.vsultra.app.domain.SeedRepoEntry
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Single Shared Local Knowledge Brain (`UnifiedBrainStore`) used identically by:
 * - Online AI (`AiOrchestratorRouter`, Firebase Gemini, BYOK)
 * - Offline AI (`AiAgentEngine.offlineDeterministicReply` / On-Device Engine)
 *
 * Persists all 67 deduplicated seed repositories, 13 language mastery profiles,
 * distilled pattern cards, Cloudflare/CodeQL/Semgrep/OWASP audit rules, and
 * crawled GitHub `SKILL.md` modules inside `internal/ai-context/unified_brain/`.
 */
class UnifiedBrainStore(
    private val context: Context,
    private val storage: InternalStorageManager,
    val skillRegistry: SkillRegistryManager,
    val memoryEngine: PersistentMemoryEngine,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val brainDir: File by lazy {
        File(storage.internalAiContextDir, "unified_brain").apply { mkdirs() }
    }

    val seedReposFile: File get() = File(brainDir, "seed_repos.json")
    val languageMatrixFile: File get() = File(brainDir, "language_matrix.json")
    val repoPatternsFile: File get() = File(brainDir, "repo_patterns.json")
    val auditRulesFile: File get() = File(brainDir, "audit_rules.json")
    val etagCacheFile: File get() = File(brainDir, "etag_cache.json")

    private val lock = Any()
    private val _initialized = MutableStateFlow(false)

    private val _repos = MutableStateFlow<List<SeedRepoEntry>>(emptyList())
    val repos: StateFlow<List<SeedRepoEntry>> = _repos.asStateFlow()

    private val _languages = MutableStateFlow<List<LanguageProfile>>(emptyList())
    val languages: StateFlow<List<LanguageProfile>> = _languages.asStateFlow()

    private val _patterns = MutableStateFlow<List<RepoPatternCard>>(emptyList())
    val patterns: StateFlow<List<RepoPatternCard>> = _patterns.asStateFlow()

    private val _auditRules = MutableStateFlow<List<AuditRuleDefinition>>(emptyList())
    val auditRules: StateFlow<List<AuditRuleDefinition>> = _auditRules.asStateFlow()

    private val _syncStatus = MutableStateFlow(BrainSyncStatus())
    val syncStatus: StateFlow<BrainSyncStatus> = _syncStatus.asStateFlow()

    suspend fun ensureInitialized(): BrainSyncStatus = withContext(Dispatchers.IO) {
        ensureInitializedSync()
    }

    fun ensureInitializedSync(): BrainSyncStatus {
        synchronized(lock) {
            if (_initialized.value && _repos.value.isNotEmpty() && _languages.value.isNotEmpty()) {
                return _syncStatus.value
            }

            copyAssetIfMissing("knowledge/seed_repos.json", seedReposFile)
            copyAssetIfMissing("knowledge/language_matrix.json", languageMatrixFile)
            copyAssetIfMissing("knowledge/repo_patterns.json", repoPatternsFile)
            copyAssetIfMissing("knowledge/audit_rules.json", auditRulesFile)

            val loadedRepos = readListOrEmpty<SeedRepoEntry>(seedReposFile)
                .distinctBy { it.url.trim().lowercase() }
            val loadedLangs = readListOrEmpty<LanguageProfile>(languageMatrixFile)
            val loadedPatterns = readListOrEmpty<RepoPatternCard>(repoPatternsFile)
            val loadedRules = readListOrEmpty<AuditRuleDefinition>(auditRulesFile)

            // Re-sync bundled assets if store was empty
            val finalRepos = if (loadedRepos.isEmpty()) readAssetList("knowledge/seed_repos.json") else loadedRepos
            val finalLangs = if (loadedLangs.isEmpty()) readAssetList("knowledge/language_matrix.json") else loadedLangs
            val finalPatterns = if (loadedPatterns.isEmpty()) readAssetList("knowledge/repo_patterns.json") else loadedPatterns
            val finalRules = if (loadedRules.isEmpty()) readAssetList("knowledge/audit_rules.json") else loadedRules

            _repos.value = finalRepos
            _languages.value = finalLangs
            _patterns.value = finalPatterns
            _auditRules.value = finalRules

            skillRegistry.refreshCatalog()
            _initialized.value = true
            return publishStatusSnapshot()
        }
    }

    fun readEtagCache(): MutableMap<String, String> {
        synchronized(lock) {
            if (!etagCacheFile.exists()) return mutableMapOf()
            return runCatching {
                json.decodeFromString<Map<String, String>>(etagCacheFile.readText()).toMutableMap()
            }.getOrDefault(mutableMapOf())
        }
    }

    fun saveEtagCache(cache: Map<String, String>) {
        synchronized(lock) {
            writeAtomic(etagCacheFile, json.encodeToString(cache))
        }
    }

    fun upsertRepoEntry(entry: SeedRepoEntry) {
        synchronized(lock) {
            ensureInitializedSync()
            val normalizedUrl = entry.url.trim().trimEnd('/').lowercase()
            val current = _repos.value.toMutableList()
            val idx = current.indexOfFirst { it.url.trim().trimEnd('/').lowercase() == normalizedUrl || it.id == entry.id }
            if (idx >= 0) {
                current[idx] = entry
            } else {
                current.add(0, entry)
            }
            _repos.value = current.distinctBy { it.url.trim().trimEnd('/').lowercase() }
            writeAtomic(seedReposFile, json.encodeToString(_repos.value))
            publishStatusSnapshot()
        }
    }

    fun upsertPatternCard(card: RepoPatternCard) {
        synchronized(lock) {
            ensureInitializedSync()
            val current = _patterns.value.toMutableList()
            val idx = current.indexOfFirst { it.id == card.id }
            if (idx >= 0) current[idx] = card else current.add(0, card)
            _patterns.value = current
            writeAtomic(repoPatternsFile, json.encodeToString(_patterns.value))
            publishStatusSnapshot()
        }
    }

    fun setSyncing(syncing: Boolean, note: String? = null) {
        val prev = _syncStatus.value
        _syncStatus.value = prev.copy(
            isSyncing = syncing,
            statusSummary = note ?: prev.statusSummary,
        )
    }

    fun publishStatusSnapshot(summaryOverride: String? = null): BrainSyncStatus {
        val reposList = _repos.value
        val langsList = _languages.value
        val patternsList = _patterns.value
        val rulesList = _auditRules.value
        val skillsList = skillRegistry.catalog.value
        val parityHash = computeParityHash(reposList, langsList, patternsList, rulesList, skillsList.map { it.id })
        val liveCount = reposList.count {
            it.state == RepoIngestionState.SYNCED_LIVE || it.state == RepoIngestionState.CACHED_NOT_MODIFIED
        }
        val status = BrainSyncStatus(
            isSyncing = _syncStatus.value.isSyncing,
            totalSeedRepos = reposList.count { !it.isCustomAdded },
            customReposCount = reposList.count { it.isCustomAdded },
            syncedLiveCount = liveCount,
            distilledSkillsCount = skillsList.size,
            languageProfilesCount = langsList.size,
            patternCardsCount = patternsList.size,
            auditRulesCount = rulesList.size,
            onlineOfflineParityHash = parityHash,
            onlineAndOfflineSynced = true,
            lastSyncedAt = maxOf(_syncStatus.value.lastSyncedAt, reposList.maxOfOrNull { it.lastSyncedAt } ?: 0L),
            statusSummary = summaryOverride
                ?: "Synced ${reposList.size} repos, ${langsList.size} languages, ${skillsList.size} skills, ${rulesList.size} audit rules [Parity $parityHash]",
        )
        _syncStatus.value = status
        return status
    }

    /**
     * Deterministic BM25-style retrieval across repos, pattern cards, language profiles,
     * and SKILL.md modules. Invoked identically by both Online and Offline AIs.
     */
    fun retrieveRelevantBrainContext(
        query: String,
        workspaceFiles: List<String> = emptyList(),
        maxPatterns: Int = 3,
        maxRepos: Int = 5,
        maxLanguages: Int = 2,
    ): String {
        val status = ensureInitializedSync()
        val tokens = tokenize(query + " " + workspaceFiles.joinToString(" "))

        val rankedPatterns = _patterns.value.map { card ->
            val hay = "${card.title} ${card.summary} ${card.keywords.joinToString(" ")} ${card.checklist.joinToString(" ")}".lowercase()
            card to scoreTokens(tokens, hay, boostKeywords = card.keywords)
        }.sortedByDescending { it.second }.take(maxPatterns)

        val rankedRepos = _repos.value.map { repo ->
            val hay = "${repo.owner}/${repo.repo} ${repo.title} ${repo.summary} ${repo.keyTakeaways.joinToString(" ")}".lowercase()
            repo to scoreTokens(tokens, hay)
        }.filter { it.second > 0 || rankedPatterns.isNotEmpty() }
            .sortedByDescending { it.second }
            .take(maxRepos)

        val rankedLangs = _languages.value.map { lang ->
            val hay = "${lang.id} ${lang.name} ${lang.whyCreated} ${lang.runtimeTradeoffs} ${lang.whenToChoose.joinToString(" ")} ${lang.securityAuditFocus.joinToString(" ")}".lowercase()
            lang to scoreTokens(tokens, hay, boostKeywords = listOf(lang.id, lang.name.lowercase()))
        }.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(maxLanguages)

        val matchedSkills: List<CodingSkillDocument> = skillRegistry.selectRelevantSkills(query, workspaceFiles, maxSkills = 2)

        return buildString {
            appendLine("=== UNIFIED GITHUB KNOWLEDGE BRAIN (Online & Offline Parity: ${status.onlineOfflineParityHash}) ===")
            appendLine("Indexed: ${status.totalSeedRepos + status.customReposCount} repos | ${status.languageProfilesCount} languages | ${status.distilledSkillsCount} SKILL.md modules | ${status.auditRulesCount} security/language audit rules.")
            if (rankedLangs.isNotEmpty()) {
                appendLine("\n[Language Mastery & Why Each Exists]")
                rankedLangs.forEach { (lang, _) ->
                    appendLine("- **${lang.name} (${lang.yearCreated})**: ${lang.whyCreated} Memory: ${lang.memoryModel} Audit: ${lang.securityAuditFocus.take(2).joinToString("; ")}")
                }
            }
            if (rankedPatterns.isNotEmpty()) {
                appendLine("\n[Distilled Architecture & Audit Patterns]")
                rankedPatterns.forEach { (p, _) ->
                    appendLine("- **${p.title}** (${p.sourceRepo}): ${p.summary} Checklist: ${p.checklist.take(3).joinToString(" | ")}")
                }
            }
            if (rankedRepos.isNotEmpty()) {
                appendLine("\n[Top Matched Knowledge Repositories]")
                rankedRepos.forEach { (r, _) ->
                    appendLine("- `${r.owner}/${r.repo}` (${r.category.label}): ${r.keyTakeaways.take(2).joinToString("; ")}")
                }
            }
            if (matchedSkills.isNotEmpty()) {
                appendLine("\n[Active Distilled SKILL.md Modules]")
                matchedSkills.forEach { doc ->
                    appendLine("- `${doc.metadata.id}`: ${doc.markdownBody.lines().filter { it.isNotBlank() }.take(5).joinToString(" / ")}")
                }
            }
        }.trimEnd()
    }

    suspend fun persistDistilledSummaryToMemory(entry: SeedRepoEntry) {
        runCatching {
            memoryEngine.upsertUserProjectMemory(
                scopeKey = "global",
                category = "github_repo",
                key = "${entry.owner}/${entry.repo}",
                value = "${entry.title}: ${entry.keyTakeaways.joinToString("; ")}",
            )
            memoryEngine.linkGraphEdge(
                fromNode = "${entry.owner}/${entry.repo}",
                relation = "DISTILLS_TO",
                toNode = entry.targetSkills.firstOrNull() ?: entry.category.name,
                rationale = entry.summary.take(200),
                verifiedFix = entry.keyTakeaways.firstOrNull().orEmpty(),
                workspaceSlug = "global",
            )
        }
    }

    fun getCurrentParityHash(): String {
        val current = ensureInitializedSync()
        return current.onlineOfflineParityHash
    }

    private fun computeParityHash(
        repos: List<SeedRepoEntry>,
        langs: List<LanguageProfile>,
        patterns: List<RepoPatternCard>,
        rules: List<AuditRuleDefinition>,
        skillIds: List<String>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val canonical = buildString {
            append("R:")
            repos.map { "${it.url}|${it.summary.hashCode()}|${it.lastSyncedAt}" }.sorted().forEach { append(it).append(';') }
            append("|L:")
            langs.map { it.id }.sorted().forEach { append(it).append(',') }
            append("|P:")
            patterns.map { it.id }.sorted().forEach { append(it).append(',') }
            append("|A:")
            rules.map { it.id }.sorted().forEach { append(it).append(',') }
            append("|S:")
            skillIds.sorted().forEach { append(it).append(',') }
        }
        return digest.digest(canonical.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
    }

    private fun tokenize(input: String): List<String> =
        Regex("[A-Za-z0-9_+#.-]{2,}")
            .findAll(input.lowercase())
            .map { it.value }
            .distinct()
            .take(24)
            .toList()

    private fun scoreTokens(
        tokens: List<String>,
        haystack: String,
        boostKeywords: List<String> = emptyList(),
    ): Int {
        var score = 0
        val boostSet = boostKeywords.map { it.lowercase() }.toSet()
        for (t in tokens) {
            if (haystack.contains(t)) {
                score += if (t in boostSet) 4 else 1
            }
        }
        return score
    }

    private fun copyAssetIfMissing(assetPath: String, destFile: File) {
        if (destFile.exists() && destFile.length() > 10L) return
        runCatching {
            val content = context.assets.open(assetPath).bufferedReader().use { it.readText() }
            if (content.isNotBlank()) writeAtomic(destFile, content)
        }
    }

    private inline fun <reified T> readListOrEmpty(file: File): List<T> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<T>>(file.readText()) }.getOrDefault(emptyList())
    }

    private inline fun <reified T> readAssetList(assetPath: String): List<T> =
        runCatching {
            val text = context.assets.open(assetPath).bufferedReader().use { it.readText() }
            json.decodeFromString<List<T>>(text)
        }.getOrDefault(emptyList())

    private fun writeAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }
}
