package com.vsultra.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vsultra.app.R
import com.vsultra.app.domain.BrainSyncStatus
import com.vsultra.app.domain.CodeAuditReport
import com.vsultra.app.domain.CodingSkillDocument
import com.vsultra.app.domain.LanguageProfile
import com.vsultra.app.domain.RepoIngestionState
import com.vsultra.app.domain.RepoKnowledgeCategory
import com.vsultra.app.domain.RepoPatternCard
import com.vsultra.app.domain.SeedRepoEntry
import com.vsultra.app.domain.SkillMetadata
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.viewmodel.VsUltraViewModel

private enum class KnowledgeTab(val label: String) {
    REPOS("Repositories"),
    LANGUAGES("Languages (13)"),
    SKILLS("Skills & Patterns"),
    AUDIT("Security Audit"),
}

@Composable
fun KnowledgeHubScreen(
    viewModel: VsUltraViewModel,
    repos: List<SeedRepoEntry>,
    languages: List<LanguageProfile>,
    patterns: List<RepoPatternCard>,
    skills: List<SkillMetadata>,
    syncStatus: BrainSyncStatus,
    latestAudit: CodeAuditReport?,
    onBack: () -> Unit,
    onAskAiPrompt: (String) -> Unit,
) {
    val extra = LocalVsExtraColors.current
    var activeTab by remember { mutableStateOf(KnowledgeTab.REPOS) }
    var selectedCategory by remember { mutableStateOf<RepoKnowledgeCategory?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var customRepoInput by remember { mutableStateOf("") }
    var previewSkillDoc by remember { mutableStateOf<CodingSkillDocument?>(null) }

    val filteredRepos = remember(repos, selectedCategory, searchQuery) {
        val q = searchQuery.trim().lowercase()
        repos.filter { repo ->
            (selectedCategory == null || repo.category == selectedCategory) &&
                (q.isEmpty() || "${repo.owner}/${repo.repo} ${repo.title} ${repo.summary}".lowercase().contains(q))
        }
    }

    val filteredLanguages = remember(languages, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) languages
        else languages.filter {
            "${it.name} ${it.whyCreated} ${it.whenToChoose.joinToString()}".lowercase().contains(q)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("knowledge_hub_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Header + Online & Offline AI Synced Badge
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("knowledge_back_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back_from_knowledge),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.title_knowledge_hub),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${syncStatus.totalSeedRepos + syncStatus.customReposCount} repos • ${syncStatus.languageProfilesCount} languages • ${syncStatus.distilledSkillsCount} skills • ${syncStatus.auditRulesCount} audit rules",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                        }
                    }

                    // Identical Online & Offline Parity Badge
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = extra.success.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extra.success.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("brain_sync_parity_badge"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = stringResource(R.string.badge_online_offline_synced),
                                tint = extra.success,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.badge_online_offline_synced),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = extra.success,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "Shared Brain Hash: ${syncStatus.onlineOfflineParityHash.ifBlank { "ready" }} • ${syncStatus.statusSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { viewModel.syncGitHubKnowledgeRepositories() },
                            enabled = !syncStatus.isSyncing,
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("sync_seed_repos_button"),
                        ) {
                            if (syncStatus.isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Text(if (syncStatus.isSyncing) "  Syncing..." else "  Sync 67 Seed Repos")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = customRepoInput,
                            onValueChange = { customRepoInput = it },
                            label = { Text("Add GitHub Repo (URL or owner/repo)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("ingest_custom_repo_input"),
                        )
                        OutlinedButton(
                            onClick = {
                                if (customRepoInput.isNotBlank()) {
                                    viewModel.ingestCustomGitHubRepo(customRepoInput.trim())
                                    customRepoInput = ""
                                }
                            },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("ingest_custom_repo_button"),
                        ) {
                            Text("Ingest")
                        }
                    }
                }
            }
        }

        // Section Tabs + Search Filter
        item {
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    KnowledgeTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = {
                                val text = when (tab) {
                                    KnowledgeTab.REPOS -> "Repos (${repos.size})"
                                    KnowledgeTab.LANGUAGES -> "Languages (${languages.size})"
                                    KnowledgeTab.SKILLS -> "Skills (${skills.size})"
                                    KnowledgeTab.AUDIT -> "Security Audit"
                                }
                                Text(text)
                            },
                            modifier = Modifier.testTag("knowledge_tab_${tab.name.lowercase()}"),
                        )
                    }
                }

                if (activeTab != KnowledgeTab.AUDIT) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search repos, languages, patterns, or rules") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("knowledge_search_input"),
                    )
                }

                if (activeTab == KnowledgeTab.REPOS) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("All (${repos.size})", style = MaterialTheme.typography.labelSmall) },
                        )
                        RepoKnowledgeCategory.entries.forEach { cat ->
                            val count = repos.count { it.category == cat }
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text("${cat.label} ($count)", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        }

        when (activeTab) {
            KnowledgeTab.REPOS -> {
                items(filteredRepos, key = { it.id }) { repo ->
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${repo.owner}/${repo.repo}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                val badgeColor = when (repo.state) {
                                    RepoIngestionState.SYNCED_LIVE, RepoIngestionState.CACHED_NOT_MODIFIED -> extra.success
                                    RepoIngestionState.FETCHING -> extra.warning
                                    RepoIngestionState.DISTILLED -> MaterialTheme.colorScheme.secondary
                                    RepoIngestionState.ERROR_USING_DISTILLED -> extra.textMuted
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = badgeColor.copy(alpha = 0.16f),
                                ) {
                                    Text(
                                        repo.state.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Text(repo.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(repo.summary, style = MaterialTheme.typography.bodySmall, color = extra.textMuted)
                            if (repo.keyTakeaways.isNotEmpty()) {
                                repo.keyTakeaways.take(3).forEach { rule ->
                                    Text("• $rule", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Text(
                                "${repo.category.label} • ${repo.lastSyncNote}",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                        }
                    }
                }
            }

            KnowledgeTab.LANGUAGES -> {
                items(filteredLanguages, key = { it.id }) { lang ->
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp).testTag("language_card_${lang.id}"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Rounded.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Text("${lang.name} (${lang.yearCreated})", style = MaterialTheme.typography.titleMedium)
                                }
                                AssistChip(
                                    onClick = { onAskAiPrompt("Why was ${lang.name} created and when should I choose it?") },
                                    label = { Text("Ask AI", style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                            Text("Creator: ${lang.creator}", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                            Text("Why It Exists: ${lang.whyCreated}", style = MaterialTheme.typography.bodySmall)
                            Text("Memory: ${lang.memoryModel}", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                            Text("Concurrency: ${lang.concurrencyModel}", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                            Text("Best For: ${lang.whenToChoose.joinToString("; ")}", style = MaterialTheme.typography.labelSmall)
                            Text("Security & Audit Focus: ${lang.securityAuditFocus.joinToString("; ")}", style = MaterialTheme.typography.labelSmall, color = extra.warning)
                            Text("Linters/Tooling: ${lang.toolingAndLinters.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFamily)
                        }
                    }
                }
            }

            KnowledgeTab.SKILLS -> {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Distilled SKILL.md Modules (${skills.size})", style = MaterialTheme.typography.titleMedium)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                skills.forEach { meta ->
                                    AssistChip(
                                        onClick = { previewSkillDoc = viewModel.skillRegistry.loadSkill(meta.id) },
                                        label = { Text(meta.id, style = MaterialTheme.typography.labelSmall) },
                                    )
                                }
                            }
                        }
                    }
                }
                items(patterns, key = { it.id }) { card ->
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(card.title, style = MaterialTheme.typography.titleSmall)
                            }
                            Text("Source: ${card.sourceRepo}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(card.summary, style = MaterialTheme.typography.bodySmall, color = extra.textMuted)
                            card.checklist.forEach { step ->
                                Text("• $step", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            KnowledgeTab.AUDIT -> {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("Cloudflare + CodeQL + OWASP + Language Auditor", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                "Runs all 5 audit phases (Reconnaissance, Coverage Hunting, Candidate Validation, Line Verification, CWE Report) across the active workspace using rules distilled from Cloudflare, CodeQL, Semgrep, OWASP, Black/Mypy, and SQLAlchemy.",
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.textMuted,
                            )
                            Button(
                                onClick = { viewModel.runWorkspaceSecurityAudit() },
                                modifier = Modifier.minimumInteractiveComponentSize().testTag("run_security_audit_button"),
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  Run Multi-Phase Workspace Audit")
                            }

                            latestAudit?.let { report ->
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text(
                                    "Workspace: ${report.workspaceSlug} • Files: ${report.filesScanned} • Findings: ${report.findings.size} • Parity: ${report.parityHash}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (report.findings.isEmpty()) extra.success else extra.warning,
                                )
                                if (report.findings.isEmpty()) {
                                    Text(
                                        "Zero vulnerabilities or language anti-patterns detected across ${report.filesScanned} file(s).",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = extra.success,
                                    )
                                } else {
                                    report.findings.forEach { f ->
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(
                                                    "[${f.severity}] ${f.title} (${f.cwe})",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                                Text("${f.relativePath}:${f.lineNumber}", style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFamily)
                                                Text(f.codeSnippet, style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFamily)
                                                Text("Fix: ${f.remediation}", style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    previewSkillDoc?.let { doc ->
        AlertDialog(
            onDismissRequest = { previewSkillDoc = null },
            title = { Text(doc.metadata.title) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ID: ${doc.metadata.id} • Source: ${doc.metadata.sourceUrl}", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                    Text(doc.markdownBody, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { previewSkillDoc = null }) { Text("Close") }
            },
        )
    }
}
