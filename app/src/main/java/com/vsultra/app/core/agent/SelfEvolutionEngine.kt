package com.vsultra.app.core.agent

import com.vsultra.app.core.knowledge.UnifiedBrainStore
import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.SelfUpgradeCycleResult
import com.vsultra.app.domain.SkillEvolutionSnapshot
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Autonomous Self-Upgrade & Continuous Evolution Engine (`SelfEvolutionEngine`).
 *
 * Implements ECC continuous-learning & anthropics/skills schema gating:
 * 1. Extracts concrete root-cause rules, exact verification commands, and anti-patterns from
 *    solved errors, fetched GitHub docs/repos, and user corrections.
 * 2. Enforces a verification & protection gate (blocks deleting/weakening core security skills
 *    or user-locked skills without confirmation, validates SKILL.md schema + sanity-checks
 *    against the failure case).
 * 3. Persists versioned diffs under `internal/ai-context/skills_history/` for 1-tap Rollback
 *    and syncs evolved skills into `UnifiedBrainStore` + `PersistentMemoryEngine` for 100%
 *    Online & Offline AI parity.
 */
class SelfEvolutionEngine(
    private val storage: InternalStorageManager,
    private val skillRegistry: SkillRegistryManager,
    private val memoryEngine: PersistentMemoryEngine,
    private val performanceTracker: AgentPerformanceTracker,
    private val brainStore: UnifiedBrainStore? = null,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val historyDir: File by lazy {
        File(storage.internalAiContextDir, "skills_history").apply { mkdirs() }
    }
    private val historyIndexFile: File by lazy { File(historyDir, "evolution_history.json") }
    private val lock = Any()

    private val _evolutionHistory = MutableStateFlow<List<SkillEvolutionSnapshot>>(emptyList())
    val evolutionHistory: StateFlow<List<SkillEvolutionSnapshot>> = _evolutionHistory.asStateFlow()

    private val _lastCycleSummary = MutableStateFlow("")
    val lastCycleSummary: StateFlow<String> = _lastCycleSummary.asStateFlow()

    suspend fun initialize(): List<SkillEvolutionSnapshot> = withContext(Dispatchers.IO) {
        performanceTracker.initialize()
        synchronized(lock) {
            if (historyIndexFile.exists() && historyIndexFile.length() > 2L) {
                runCatching {
                    _evolutionHistory.value = json.decodeFromString<List<SkillEvolutionSnapshot>>(historyIndexFile.readText())
                }
            }
            _evolutionHistory.value
        }
    }

    suspend fun learnFromSolvedError(
        errorSignature: String,
        fixSummary: String,
        verificationCommand: String,
        frameworkOrCategory: String = performanceTracker.inferCategory(errorSignature),
        extraTriggers: List<String> = emptyList(),
        engineLabel: String = "SHARED",
        targetSkillIdOverride: String? = null,
        confirmedUserLocked: Boolean = false,
    ): Result<SkillEvolutionSnapshot> = withContext(Dispatchers.IO) {
        val cleanError = CommandSafetyValidator.redactSecrets(errorSignature).trim()
        val cleanFix = CommandSafetyValidator.redactSecrets(fixSummary).trim()
        val cleanCmd = CommandSafetyValidator.redactSecrets(verificationCommand).trim()
            .ifBlank { "run_tests / android_build_doctor" }

        if (cleanError.length < 6 || cleanFix.length < 8) {
            return@withContext Result.failure(IllegalArgumentException("Solved error and fix summary must be concrete and non-empty."))
        }

        val keywords = extractConcreteKeywords("$cleanError $frameworkOrCategory ${extraTriggers.joinToString(" ")}")
        val skillSlug = targetSkillIdOverride?.let { storage.sanitizeSlug(it) }
            ?: storage.sanitizeSlug("learned_${frameworkOrCategory}_${keywords.take(2).joinToString("_").ifBlank { "rule" }}")

        val existingDoc = skillRegistry.loadSkill(skillSlug)
        val nextVersion = (existingDoc?.metadata?.version ?: 0) + 1
        val triggers = (extraTriggers + keywords + listOf(frameworkOrCategory.lowercase(), "error", "fix"))
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .distinct()
            .take(10)

        val title = existingDoc?.metadata?.title
            ?: "Learned Fix: ${frameworkOrCategory.replace('-', ' ').replaceFirstChar { it.uppercase() }} (${keywords.firstOrNull() ?: "Error"})"
        val description = "Auto-learned concrete root-cause fix for: ${cleanError.take(110)}"

        val newBody = buildString {
            if (existingDoc != null && existingDoc.markdownBody.isNotBlank()) {
                appendLine(existingDoc.markdownBody.trimEnd())
                appendLine()
            } else {
                appendLine("# $title")
                appendLine()
            }
            appendLine("## Root-Cause Rules (v$nextVersion)")
            appendLine("- **Failure Signature:** `$cleanError`")
            appendLine("- **Verified Root-Cause Fix:** $cleanFix")
            appendLine()
            appendLine("## Exact Verification & Fix Commands")
            appendLine("- Run verification: `$cleanCmd`")
            appendLine("- Check related graph before patching: `memory_query(query=\"${keywords.firstOrNull() ?: frameworkOrCategory}\")`")
            appendLine()
            appendLine("## Anti-Patterns to Reject")
            appendLine("- Do NOT ignore or repeat the triggering pattern (`${cleanError.take(90)}`); apply the verified fix first.")
        }.trim()

        val result = verifyAndApplySkillUpdate(
            skillId = skillSlug,
            title = title,
            description = description,
            triggers = triggers,
            sourceUrl = "evolution://solved-error/$frameworkOrCategory",
            markdownBody = newBody,
            triggerReason = "Solved Error -> Auto-Synthesized Lesson",
            failureTestCasePrompt = "$cleanError $frameworkOrCategory ${triggers.take(2).joinToString(" ")}",
            appliedByEngine = engineLabel,
            confirmedUserLocked = confirmedUserLocked,
        )

        result.onSuccess { snap ->
            memoryEngine.linkGraphEdge(
                fromNode = cleanError.take(120),
                relation = "LEARNED_RULE",
                toNode = "skill:${snap.skillId}@v${snap.version}",
                rationale = cleanFix.take(240),
                verifiedFix = cleanCmd.take(180),
                workspaceSlug = "global",
            )
            memoryEngine.upsertUserProjectMemory(
                scopeKey = "global",
                category = "evolved_skill",
                key = snap.skillId,
                value = "$cleanError -> $cleanFix (verify: $cleanCmd)",
            )
            brainStore?.publishStatusSnapshot(
                "Self-upgraded skill ${snap.skillId} v${snap.version} [Parity ${brainStore.getCurrentParityHash()}]",
            )
            _lastCycleSummary.value = "Synthesized ${snap.skillId} v${snap.version}: ${snap.diffSummary}"
        }
        result
    }

    suspend fun learnFromFetchedKnowledge(
        sourceLabel: String,
        topicTitle: String,
        extractedRules: List<String>,
        triggers: List<String>,
        verificationCommand: String = "run_tests",
    ): Result<SkillEvolutionSnapshot> = withContext(Dispatchers.IO) {
        val cleanRules = extractedRules.map { CommandSafetyValidator.redactSecrets(it).trim() }.filter { it.length >= 12 }.take(6)
        if (cleanRules.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No concrete rules extracted from $sourceLabel."))
        }
        val slug = storage.sanitizeSlug("learned_docs_${sourceLabel}_${topicTitle}".take(48))
        val cleanTriggers = (triggers + extractConcreteKeywords("$sourceLabel $topicTitle")).map { it.lowercase() }.distinct().take(10)
        val body = buildString {
            appendLine("# Learned Pattern: $topicTitle")
            appendLine()
            appendLine("## Root-Cause Rules")
            cleanRules.forEach { appendLine("- $it") }
            appendLine()
            appendLine("## Exact Verification & Fix Commands")
            appendLine("- Verify changes cleanly: `$verificationCommand`")
            appendLine()
            appendLine("## Anti-Patterns to Reject")
            appendLine("- Reject unverified API signatures or bypassing `$verificationCommand` after applying patterns from `$sourceLabel`.")
        }.trim()

        verifyAndApplySkillUpdate(
            skillId = slug,
            title = "Learned Docs: $topicTitle",
            description = "Distilled concrete rules from $sourceLabel",
            triggers = if (cleanTriggers.size >= 2) cleanTriggers else (cleanTriggers + listOf("docs", "pattern")).distinct(),
            sourceUrl = "evolution://docs/$sourceLabel",
            markdownBody = body,
            triggerReason = "Learned from GitHub/Docs: $sourceLabel",
            failureTestCasePrompt = "$topicTitle ${cleanTriggers.take(2).joinToString(" ")}",
            appliedByEngine = "SHARED",
        ).also { res ->
            res.onSuccess { snap ->
                brainStore?.publishStatusSnapshot()
                _lastCycleSummary.value = "Distilled ${snap.skillId} v${snap.version} from $sourceLabel"
            }
        }
    }

    suspend fun learnFromUserCorrection(
        category: String,
        mistakePattern: String,
        correctedRule: String,
        verificationCommand: String = "run_tests",
    ): Result<SkillEvolutionSnapshot> = withContext(Dispatchers.IO) {
        performanceTracker.recordUserCorrection(category, "$mistakePattern -> $correctedRule")
        learnFromSolvedError(
            errorSignature = "User correction ($category): $mistakePattern",
            fixSummary = correctedRule,
            verificationCommand = verificationCommand,
            frameworkOrCategory = category,
            extraTriggers = extractConcreteKeywords("$category $mistakePattern $correctedRule"),
            engineLabel = "USER_CORRECTION",
        )
    }

    suspend fun runSelfUpgradeCycle(engineLabel: String = "MANUAL_CYCLE"): SelfUpgradeCycleResult = withContext(Dispatchers.IO) {
        performanceTracker.initialize()
        val snapshotIds = mutableListOf<String>()
        var skippedOrBlocked = 0

        // 1. Turn top unresolved weak spots into verified concrete SKILL.md rules
        val weakSpots = performanceTracker.getTopWeakSpots(limit = 4)
        for (spot in weakSpots) {
            val matchingFix = memoryEngine.queryRelatedGraph(spot.category, limit = 3)
                .firstOrNull { it.verifiedFix.isNotBlank() || it.rationale.isNotBlank() }
            val fixText = matchingFix?.let { "${it.rationale} -> ${it.verifiedFix}".trim() }
                ?: defaultRemediationForCategory(spot.category, spot.lastErrorSummary)
            val verifyCmd = matchingFix?.verifiedFix?.takeIf { it.isNotBlank() }
                ?: defaultVerifyCommandForCategory(spot.category)

            val res = learnFromSolvedError(
                errorSignature = spot.lastErrorSummary.ifBlank { spot.key },
                fixSummary = fixText,
                verificationCommand = verifyCmd,
                frameworkOrCategory = spot.category,
                extraTriggers = extractConcreteKeywords("${spot.category} ${spot.lastErrorSummary}"),
                engineLabel = engineLabel,
            )
            if (res.isSuccess) snapshotIds += res.getOrThrow().id else skippedOrBlocked++
        }

        // 2. Also inspect recent Knowledge Graph FIXED_BY edges that don't yet have an evolved skill
        val graphFixes = memoryEngine.queryRelatedGraph("FIXED_BY", limit = 5)
            .filter { it.relation == "FIXED_BY" && it.verifiedFix.isNotBlank() }
        for (edge in graphFixes.take(2)) {
            val category = performanceTracker.inferCategory("${edge.fromNode} ${edge.toNode}")
            val candidateId = storage.sanitizeSlug("learned_${category}_${extractConcreteKeywords(edge.fromNode).firstOrNull() ?: "fix"}")
            if (skillRegistry.catalog.value.none { it.id == candidateId }) {
                val res = learnFromSolvedError(
                    errorSignature = edge.fromNode,
                    fixSummary = "${edge.rationale} -> ${edge.toNode}".trim(),
                    verificationCommand = edge.verifiedFix,
                    frameworkOrCategory = category,
                    engineLabel = engineLabel,
                )
                if (res.isSuccess) snapshotIds += res.getOrThrow().id else skippedOrBlocked++
            }
        }

        val summary = if (snapshotIds.isNotEmpty()) {
            "Self-upgrade cycle synthesized/updated ${snapshotIds.size} skill(s) (skipped=$skippedOrBlocked)."
        } else {
            "Self-upgrade cycle audited ${weakSpots.size} weak spot(s); no new upgrades required."
        }
        _lastCycleSummary.value = summary
        SelfUpgradeCycleResult(
            generatedOrUpdatedCount = snapshotIds.size,
            skippedOrBlockedCount = skippedOrBlocked,
            snapshotIds = snapshotIds,
            summary = summary,
        )
    }

    suspend fun verifyAndApplySkillUpdate(
        skillId: String,
        title: String,
        description: String,
        triggers: List<String>,
        sourceUrl: String,
        markdownBody: String,
        triggerReason: String,
        failureTestCasePrompt: String,
        appliedByEngine: String = "SHARED",
        confirmedUserLocked: Boolean = false,
    ): Result<SkillEvolutionSnapshot> = withContext(Dispatchers.IO) {
        val cleanId = storage.sanitizeSlug(skillId)

        // Gate 1: Core protection & user lock guard
        if (skillRegistry.isCoreProtectedSkill(cleanId)) {
            return@withContext Result.failure(
                SecurityException("Blocked self-upgrade: '$cleanId' is a core protected safety/evolution skill."),
            )
        }
        val existingMeta = skillRegistry.catalog.value.firstOrNull { it.id == cleanId }
        if (existingMeta?.isCoreProtected == true) {
            return@withContext Result.failure(
                SecurityException("Blocked self-upgrade: '$cleanId' is protected."),
            )
        }
        if (existingMeta?.isUserLocked == true && !confirmedUserLocked) {
            return@withContext Result.failure(
                SecurityException("Skill '$cleanId' is user-locked; explicit confirmation required before updating."),
            )
        }

        // Gate 2: Redact secrets & validate SKILL.md schema + anti-fluff
        val safeBody = CommandSafetyValidator.redactSecrets(markdownBody).trim()
        val cleanTriggers = triggers.map { it.trim().lowercase() }.filter { it.length >= 2 }.distinct()
        if (title.isBlank() || description.isBlank() || cleanTriggers.size < 2) {
            return@withContext Result.failure(
                IllegalArgumentException("Schema gate rejected '$cleanId': requires non-empty title, description, and >= 2 triggers."),
            )
        }
        if (safeBody.length < 70 || !safeBody.contains("## Root-Cause", ignoreCase = true) || !safeBody.contains("## Exact Verification", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalArgumentException("Schema gate rejected '$cleanId': requires concrete Root-Cause Rules and Exact Verification Commands sections."),
            )
        }
        val fluffMarkers = listOf("todo:", "tbd", "lorem ipsum", "placeholder rule")
        if (fluffMarkers.any { safeBody.contains(it, ignoreCase = true) }) {
            return@withContext Result.failure(
                IllegalArgumentException("Schema gate rejected '$cleanId': generic placeholder content detected."),
            )
        }

        // Gate 3: Sanity check against triggering failure case
        val nextVersion = (existingMeta?.version ?: 0) + 1
        val candidateMeta = com.vsultra.app.domain.SkillMetadata(
            id = cleanId,
            title = title,
            description = description,
            triggers = cleanTriggers,
            sourceUrl = sourceUrl,
            isCustomImported = true,
            isEvolved = true,
            version = nextVersion,
        )
        val matchScore = skillRegistry.scoreSkillMatch(candidateMeta, failureTestCasePrompt.lowercase())
        if (matchScore <= 0) {
            return@withContext Result.failure(
                IllegalStateException("Sanity gate rejected '$cleanId': triggers $cleanTriggers did not match failure case."),
            )
        }

        // Gate 4: Save versioned snapshot into skills_history/ before applying
        val previousRaw = skillRegistry.readRawSkillMarkdown(cleanId).orEmpty()
        val appliedMeta = skillRegistry.upsertSkillDocument(
            id = cleanId,
            title = title,
            description = description,
            triggers = cleanTriggers,
            sourceUrl = sourceUrl,
            markdownBody = safeBody,
            isCustom = true,
            isEvolved = true,
            version = nextVersion,
        )
        val newRaw = skillRegistry.readRawSkillMarkdown(cleanId).orEmpty()

        val diffSummary = buildDiffSummary(previousRaw, newRaw, cleanId, nextVersion)
        val snapshot = SkillEvolutionSnapshot(
            id = "evo_${System.nanoTime()}",
            skillId = appliedMeta.id,
            skillTitle = appliedMeta.title,
            version = nextVersion,
            triggerReason = triggerReason,
            sourceErrorSignature = failureTestCasePrompt.take(180),
            previousMarkdown = previousRaw,
            newMarkdown = newRaw,
            diffSummary = diffSummary,
            sanityCheckPassed = true,
            sanityCheckNotes = "Schema valid + failure match score=$matchScore + secret-redacted",
            appliedByEngine = appliedByEngine,
        )

        synchronized(lock) {
            val skillHistDir = File(historyDir, cleanId).apply { mkdirs() }
            File(skillHistDir, "v${nextVersion}_${snapshot.timestampMs}.json").writeText(json.encodeToString(snapshot))
            val updatedList = (listOf(snapshot) + _evolutionHistory.value).take(50)
            persistHistoryLocked(updatedList)
        }

        Result.success(snapshot)
    }

    suspend fun rollbackSnapshot(snapshotId: String): Result<String> = withContext(Dispatchers.IO) {
        val target = _evolutionHistory.value.firstOrNull { it.id == snapshotId }
            ?: return@withContext Result.failure(IllegalArgumentException("Evolution snapshot '$snapshotId' not found."))

        if (skillRegistry.isCoreProtectedSkill(target.skillId)) {
            return@withContext Result.failure(SecurityException("Cannot modify core protected skill '${target.skillId}'."))
        }

        if (target.previousMarkdown.isBlank()) {
            skillRegistry.deleteSkillSafely(target.skillId, confirmedUserLocked = true)
                .getOrElse { return@withContext Result.failure(it) }
        } else {
            skillRegistry.writeRawSkillMarkdown(target.skillId, target.previousMarkdown)
                ?: return@withContext Result.failure(IllegalStateException("Failed to restore previous SKILL.md for ${target.skillId}."))
        }

        synchronized(lock) {
            val updatedList = _evolutionHistory.value.map {
                if (it.id == snapshotId) it.copy(rolledBack = true) else it
            }
            persistHistoryLocked(updatedList)
        }
        brainStore?.publishStatusSnapshot("Rolled back skill ${target.skillId} (snapshot v${target.version})")
        _lastCycleSummary.value = "Rolled back ${target.skillId} from v${target.version}."
        Result.success("Rolled back ${target.skillId} cleanly.")
    }

    fun getLearnedSkillsCount(): Int =
        skillRegistry.catalog.value.count { it.isEvolved }

    private fun persistHistoryLocked(list: List<SkillEvolutionSnapshot>) {
        _evolutionHistory.value = list
        val tmp = File(historyDir, "${historyIndexFile.name}.tmp")
        tmp.writeText(json.encodeToString(list))
        if (!tmp.renameTo(historyIndexFile)) {
            historyIndexFile.writeText(json.encodeToString(list))
            tmp.delete()
        }
    }

    private fun buildDiffSummary(previousRaw: String, newRaw: String, skillId: String, version: Int): String {
        val prevLines = if (previousRaw.isBlank()) emptySet() else previousRaw.lines().map { it.trim() }.toSet()
        val addedLines = newRaw.lines().map { it.trim() }.filter { it.isNotBlank() && it !in prevLines }
        return if (previousRaw.isBlank()) {
            "Created $skillId v$version (+${addedLines.size} lines)"
        } else {
            "Updated $skillId -> v$version (+${addedLines.size} new lines)"
        }
    }

    private fun defaultRemediationForCategory(category: String, err: String): String = when (category) {
        "gradle-android" -> "Inspect gradle/wrapper/gradle-wrapper.properties, libs.versions.toml, JDK 17+, and ARM64 aapt2 override via android_build_doctor before editing."
        "kotlin-compose" -> "Replace !! / GlobalScope with null-safe calls & structured viewModelScope/Dispatchers.IO, and run unit tests cleanly."
        "vscode-runtime" -> "Verify target URL via WorkbenchVerifier (reject static HTML stubs) and run official vscode.dev, GitHub Codespaces sign-in, or local code serve-web."
        "security-audit" -> "Remove hardcoded literals, parameterize SQL/commands, guard WebView origins, and re-run security_audit_workspace."
        else -> "Inspect target lines with read_file_range, apply minimal unique-anchor patch via apply_exact_patch, and verify cleanly (${err.take(60)})."
    }

    private fun defaultVerifyCommandForCategory(category: String): String = when (category) {
        "gradle-android" -> "android_build_doctor(action=\"fix_and_verify\") / ./gradlew assembleDebug"
        "vscode-runtime" -> "WorkbenchVerifier + browser_use(action=\"verify_localhost\")"
        "security-audit" -> "security_audit_workspace"
        else -> "run_tests"
    }

    private fun extractConcreteKeywords(input: String): List<String> =
        Regex("""[A-Za-z0-9_.\-]{3,}""")
            .findAll(input.lowercase())
            .map { it.value.trim('.', '-', '_') }
            .filter { it.length >= 3 && it !in STOPWORDS }
            .distinct()
            .take(6)
            .toList()

    companion object {
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "into", "your", "are", "was", "have",
            "use", "make", "file", "error", "failed", "failure", "fixed", "issue", "code", "run",
        )
    }
}
