package com.vsultra.app.core.knowledge

import com.vsultra.app.core.runtime.CommandSafetyValidator
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoPatternCard
import com.vsultra.app.domain.SeedRepoEntry

/**
 * Distills raw crawled repository documentation (`README.md`, `SKILL.md`, `AGENTS.md`, `CLAUDE.md`,
 * `rules/`, manifests) into compact, context-window-friendly `SKILL.md` playbooks and
 * `RepoPatternCard`s stored in `UnifiedBrainStore` + `SkillRegistryManager`.
 */
class RepoKnowledgeDistiller(
    private val brainStore: UnifiedBrainStore,
) {
    suspend fun distillAndPersist(bundle: CrawledRepoBundle): SeedRepoEntry {
        val entry = bundle.entry
        if (bundle.notModified304) {
            val updated = entry.copy(
                state = RepoIngestionState.CACHED_NOT_MODIFIED,
                lastSyncedAt = System.currentTimeMillis(),
                lastSyncNote = "ETag 304 unchanged (cache hit)",
            )
            brainStore.upsertRepoEntry(updated)
            return updated
        }

        val now = System.currentTimeMillis()
        val readmeText = bundle.fetchedDocs["README.md"].orEmpty()
        val agentsText = bundle.fetchedDocs["AGENTS.md"] ?: bundle.fetchedDocs["CLAUDE.md"].orEmpty()
        val extractedTakeaways = extractConciseTakeaways(readmeText, agentsText, bundle.fetchedDocs.keys.toList())
        val finalTakeaways = if (extractedTakeaways.isNotEmpty()) {
            (extractedTakeaways + entry.keyTakeaways).distinct().take(5)
        } else {
            entry.keyTakeaways
        }

        val summary = CommandSafetyValidator.redactSecrets(
            bundle.description.ifBlank { entry.summary },
        ).take(260)

        // Register each discovered SKILL.md pack cleanly in shared SkillRegistryManager
        val createdSkillIds = mutableListOf<String>()
        bundle.discoveredSkillDocs.entries.forEachIndexed { idx, (skillPath, markdown) ->
            val cleanSkillSlug = "repo_${entry.owner}_${entry.repo}_${idx}".lowercase()
                .replace(Regex("[^a-z0-9_-]+"), "_")
            val cleanedMd = CommandSafetyValidator.redactSecrets(markdown).take(6_000)
            val parsedFm = parseYamlFrontmatter(cleanedMd)
            val title = parsedFm.title
                ?: extractMarkdownHeading(parsedFm.body)
                ?: "${entry.repo} ($skillPath)"
            val desc = parsedFm.description
                ?: "Distilled from ${entry.owner}/${entry.repo} ($skillPath): $summary".take(180)
            val triggers = (
                parsedFm.triggers +
                    listOf(entry.repo.lowercase(), entry.owner.lowercase()) +
                    bundle.topics +
                    extractLanguageTriggers(parsedFm.body)
                ).map { it.trim().lowercase() }
                .filter { it.length >= 2 }
                .distinct()
                .take(10)
            val meta = brainStore.skillRegistry.upsertSkillDocument(
                id = cleanSkillSlug,
                title = title,
                description = desc,
                triggers = triggers,
                sourceUrl = "${entry.url}/blob/${bundle.defaultBranch}/$skillPath",
                markdownBody = parsedFm.body,
                isCustom = entry.isCustomAdded,
            )
            createdSkillIds += meta.id
        }

        // Synthesize a compact fallback SKILL.md if repo has README/AGENTS/CLAUDE without explicit SKILL.md
        if (createdSkillIds.isEmpty() && (readmeText.isNotBlank() || agentsText.isNotBlank() || entry.isCustomAdded)) {
            val fallbackId = "repo_${entry.owner}_${entry.repo}".lowercase()
                .replace(Regex("[^a-z0-9_-]+"), "_")
            val distilledBody = buildString {
                appendLine("# ${entry.title} (`${entry.owner}/${entry.repo}`)")
                appendLine(summary)
                if (finalTakeaways.isNotEmpty()) {
                    appendLine()
                    appendLine("## Distilled Engineering Rules")
                    finalTakeaways.forEach { appendLine("- $it") }
                }
                if (agentsText.isNotBlank()) {
                    appendLine()
                    appendLine("## Agent Conventions")
                    appendLine(CommandSafetyValidator.redactSecrets(agentsText).lines().take(18).joinToString("\n"))
                }
                if (bundle.linkedUpstreamRepos.isNotEmpty()) {
                    appendLine()
                    appendLine("## Linked Upstream Skills/Repos (${bundle.linkedUpstreamRepos.size})")
                    bundle.linkedUpstreamRepos.take(6).forEach { appendLine("- $it") }
                }
            }
            val meta = brainStore.skillRegistry.upsertSkillDocument(
                id = fallbackId,
                title = entry.title,
                description = summary.take(180),
                triggers = (listOf(entry.repo.lowercase(), entry.owner.lowercase()) + bundle.topics + extractLanguageTriggers(readmeText))
                    .distinct()
                    .take(10),
                sourceUrl = entry.url,
                markdownBody = distilledBody,
                isCustom = entry.isCustomAdded,
            )
            createdSkillIds += meta.id
        }

        // Update compact pattern card in shared brain
        if (finalTakeaways.isNotEmpty()) {
            brainStore.upsertPatternCard(
                RepoPatternCard(
                    id = "pattern_${entry.id}",
                    sourceRepo = "${entry.owner}/${entry.repo}",
                    category = entry.category.label,
                    title = entry.title,
                    summary = summary,
                    checklist = finalTakeaways,
                    keywords = (listOf(entry.repo.lowercase(), entry.owner.lowercase()) + bundle.topics).distinct(),
                ),
            )
        }

        val updatedEntry = entry.copy(
            summary = summary,
            keyTakeaways = finalTakeaways,
            targetSkills = (entry.targetSkills + createdSkillIds).distinct(),
            state = RepoIngestionState.SYNCED_LIVE,
            stars = bundle.stars,
            defaultBranch = bundle.defaultBranch,
            etag = bundle.newEtag,
            discoveredUpstreamSkills = bundle.discoveredSkillDocs.size + bundle.linkedUpstreamRepos.size,
            lastSyncedAt = now,
            lastSyncNote = "Live synced: ${bundle.fetchedDocs.size} docs, ${bundle.discoveredSkillDocs.size} SKILL.md, ${bundle.linkedUpstreamRepos.size} upstream links",
        )
        brainStore.upsertRepoEntry(updatedEntry)
        brainStore.persistDistilledSummaryToMemory(updatedEntry)
        return updatedEntry
    }

    private fun extractConciseTakeaways(
        readme: String,
        agents: String,
        fetchedFileNames: List<String>,
    ): List<String> {
        val combined = "$agents\n$readme"
        if (combined.isBlank()) return emptyList()
        val bulletLines = combined.lines()
            .map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") || it.matches(Regex("^\\d+\\.\\s+.*")) }
            .map { it.removePrefix("- ").removePrefix("* ").replace(Regex("^\\d+\\.\\s+"), "").trim() }
            .map { it.replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1").replace("`", "").trim() }
            .filter { it.length in 18..140 && !it.lowercase().startsWith("http") && !it.lowercase().contains("license") }
            .map { CommandSafetyValidator.redactSecrets(it) }
            .distinct()
            .take(4)
            .toMutableList()

        if (bulletLines.isEmpty() && fetchedFileNames.isNotEmpty()) {
            bulletLines += "Manifests & docs indexed: ${fetchedFileNames.joinToString(", ")}"
        }
        return bulletLines
    }

    private data class ParsedFrontmatter(
        val title: String?,
        val description: String?,
        val triggers: List<String>,
        val body: String,
    )

    private fun parseYamlFrontmatter(markdown: String): ParsedFrontmatter {
        val text = markdown.trim()
        if (!text.startsWith("---")) {
            return ParsedFrontmatter(null, null, emptyList(), text)
        }
        val endIdx = text.indexOf("\n---", startIndex = 3)
        if (endIdx <= 0) {
            return ParsedFrontmatter(null, null, emptyList(), text)
        }
        val fm = text.substring(3, endIdx).trim()
        val body = text.substring(endIdx + 4).trim()
        var title: String? = null
        var desc: String? = null
        var triggers: List<String> = emptyList()
        fm.lines().forEach { line ->
            val k = line.substringBefore(":").trim().lowercase()
            val v = line.substringAfter(":", "").trim()
            when (k) {
                "title" -> if (v.isNotBlank()) title = v.take(90)
                "description" -> if (v.isNotBlank()) desc = v.take(180)
                "triggers" -> if (v.isNotBlank()) triggers = v.split(',').map { it.trim() }.filter { it.isNotBlank() }
            }
        }
        return ParsedFrontmatter(title, desc, triggers, body)
    }

    private fun extractMarkdownHeading(markdown: String): String? =
        markdown.lines().firstOrNull { it.trim().startsWith("# ") }?.trim()?.removePrefix("# ")?.trim()?.take(90)

    private fun extractLanguageTriggers(text: String): List<String> {
        val candidates = listOf(
            "kotlin", "java", "python", "fastapi", "mypy", "black", "sqlalchemy", "sqlmodel",
            "typescript", "javascript", "react", "next", "rust", "go", "cpp", "c++",
            "swift", "php", "ruby", "csharp", "android", "compose", "security", "codeql", "owasp", "seo",
        )
        val lower = text.lowercase()
        return candidates.filter { lower.contains(it) }.take(6)
    }
}
