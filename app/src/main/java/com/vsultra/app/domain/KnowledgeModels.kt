package com.vsultra.app.domain

import kotlinx.serialization.Serializable

@Serializable
enum class RepoKnowledgeCategory(val label: String) {
    SKILLS_HUB("Skills Hubs"),
    SECURITY_AUDIT("Security & Audit"),
    AI_HARNESS_MEMORY("AI Harness & Memory"),
    LANGUAGE_INTERNALS("Languages & Internals"),
    ANDROID_SYSTEMS("Android & Systems"),
}

@Serializable
enum class RepoIngestionState(val label: String) {
    DISTILLED("Distilled"),
    FETCHING("Syncing Live"),
    SYNCED_LIVE("Synced Live"),
    CACHED_NOT_MODIFIED("Cached (304)"),
    ERROR_USING_DISTILLED("Offline Fallback"),
}

@Serializable
data class SeedRepoEntry(
    val id: String,
    val url: String,
    val owner: String,
    val repo: String,
    val category: RepoKnowledgeCategory,
    val title: String,
    val summary: String,
    val keyTakeaways: List<String> = emptyList(),
    val targetSkills: List<String> = emptyList(),
    val state: RepoIngestionState = RepoIngestionState.DISTILLED,
    val stars: Int = 0,
    val defaultBranch: String = "main",
    val etag: String = "",
    val discoveredUpstreamSkills: Int = 0,
    val lastSyncedAt: Long = 0L,
    val lastSyncNote: String = "Pre-distilled offline knowledge ready",
    val isCustomAdded: Boolean = false,
)

@Serializable
data class LanguageProfile(
    val id: String,
    val name: String,
    val yearCreated: Int,
    val creator: String,
    val whyCreated: String,
    val memoryModel: String,
    val concurrencyModel: String,
    val typeSystem: String,
    val runtimeTradeoffs: String,
    val whenToChoose: List<String> = emptyList(),
    val whenToAvoid: List<String> = emptyList(),
    val securityAuditFocus: List<String> = emptyList(),
    val toolingAndLinters: List<String> = emptyList(),
    val idiomaticExample: String = "",
)

@Serializable
data class RepoPatternCard(
    val id: String,
    val sourceRepo: String,
    val category: String,
    val title: String,
    val summary: String,
    val checklist: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
)

@Serializable
data class AuditRuleDefinition(
    val id: String,
    val source: String,
    val cwe: String,
    val severity: String, // CRITICAL | HIGH | MEDIUM | LOW
    val title: String,
    val languages: List<String> = emptyList(),
    val regex: String,
    val excludeRegex: String = "",
    val remediation: String,
)

@Serializable
data class AuditFinding(
    val ruleId: String,
    val cwe: String,
    val severity: String,
    val title: String,
    val relativePath: String,
    val lineNumber: Int,
    val codeSnippet: String,
    val sourceReference: String,
    val remediation: String,
)

@Serializable
data class CodeAuditReport(
    val workspaceScope: String,
    val workspaceSlug: String,
    val filesScanned: Int,
    val detectedLanguages: List<String>,
    val findings: List<AuditFinding>,
    val phasesCompleted: List<String>,
    val parityHash: String,
    val generatedAt: Long = System.currentTimeMillis(),
) {
    fun toMarkdown(): String = buildString {
        appendLine("## Multi-Phase Security & Language Audit (`$workspaceSlug`)")
        appendLine("- **Phases:** ${phasesCompleted.joinToString(" -> ")}")
        appendLine("- **Files Scanned:** $filesScanned | **Detected Stack:** ${detectedLanguages.ifEmpty { listOf("None") }.joinToString(", ")}")
        appendLine("- **Shared Brain Parity:** `$parityHash` (Online & Offline AI identical)")
        appendLine()
        if (findings.isEmpty()) {
            appendLine("**PASS (0 findings):** No hardcoded secrets, SQL/command injection sinks, unsafe WebView flags, or language anti-patterns matched across $filesScanned file(s).")
        } else {
            val grouped = findings.groupBy { it.severity }
            appendLine("**Findings (${findings.size}):** CRITICAL=${grouped["CRITICAL"]?.size ?: 0}, HIGH=${grouped["HIGH"]?.size ?: 0}, MEDIUM=${grouped["MEDIUM"]?.size ?: 0}, LOW=${grouped["LOW"]?.size ?: 0}")
            appendLine()
            findings.take(25).forEachIndexed { idx, f ->
                appendLine("${idx + 1}. **[${f.severity}] ${f.title}** (`${f.cwe}` • `${f.relativePath}:${f.lineNumber}`)")
                appendLine("   - Evidence: `${f.codeSnippet}`")
                appendLine("   - Source Rule: ${f.sourceReference}")
                appendLine("   - Remediation: ${f.remediation}")
            }
        }
    }.trimEnd()
}

@Serializable
data class LanguageComparisonReport(
    val query: String,
    val primaryRecommendation: LanguageProfile,
    val alternatives: List<LanguageProfile>,
    val rationale: String,
    val parityHash: String,
) {
    fun toMarkdown(): String = buildString {
        appendLine("## Polyglot Language Philosophy & Recommendation")
        appendLine("- **Shared Brain Parity:** `$parityHash` (identical Online & Offline analysis)")
        appendLine("- **Top Pick:** **${primaryRecommendation.name}** (Created ${primaryRecommendation.yearCreated} by ${primaryRecommendation.creator})")
        appendLine("- **Why It Exists:** ${primaryRecommendation.whyCreated}")
        appendLine("- **Memory & Concurrency:** ${primaryRecommendation.memoryModel} | ${primaryRecommendation.concurrencyModel}")
        appendLine("- **Trade-offs:** ${primaryRecommendation.runtimeTradeoffs}")
        appendLine("- **Best For:** ${primaryRecommendation.whenToChoose.joinToString("; ")}")
        appendLine("- **Avoid When:** ${primaryRecommendation.whenToAvoid.joinToString("; ")}")
        appendLine("- **Security & Audit Stack:** ${primaryRecommendation.securityAuditFocus.joinToString("; ")}")
        appendLine("- **Tooling / Linters:** ${primaryRecommendation.toolingAndLinters.joinToString(", ")}")
        if (primaryRecommendation.idiomaticExample.isNotBlank()) {
            appendLine("```")
            appendLine(primaryRecommendation.idiomaticExample)
            appendLine("```")
        }
        if (alternatives.isNotEmpty()) {
            appendLine()
            appendLine("### Compared Alternatives")
            alternatives.forEach { alt ->
                appendLine("- **${alt.name} (${alt.yearCreated})**: *Why created:* ${alt.whyCreated} | *Trade-off:* ${alt.runtimeTradeoffs}")
            }
        }
    }.trimEnd()
}

@Serializable
data class BrainSyncStatus(
    val isSyncing: Boolean = false,
    val totalSeedRepos: Int = 0,
    val customReposCount: Int = 0,
    val syncedLiveCount: Int = 0,
    val distilledSkillsCount: Int = 0,
    val languageProfilesCount: Int = 0,
    val patternCardsCount: Int = 0,
    val auditRulesCount: Int = 0,
    val onlineOfflineParityHash: String = "",
    val onlineAndOfflineSynced: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val statusSummary: String = "Shared Brain ready (Online & Offline parity active)",
)
