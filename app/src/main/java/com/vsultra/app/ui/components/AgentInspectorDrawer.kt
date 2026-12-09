package com.vsultra.app.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Upgrade
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.SkillEvolutionSnapshot
import com.vsultra.app.domain.SkillMetadata

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentInspectorBottomSheet(
    inspectorState: AgentInspectorState,
    availableSkills: List<SkillMetadata>,
    recentSteps: List<AgentExecutionStep>,
    pendingConfirmation: PendingToolConfirmation?,
    onDismiss: () -> Unit,
    onRunBuildDoctor: () -> Unit,
    onVerifyBrowser: (String) -> Unit,
    onLoadSkill: (String) -> Unit,
    onImportSkillUrl: (String) -> Unit,
    onQueryMemory: (String) -> Unit,
    onStopBackgroundProcess: (String) -> Unit,
    onApproveConfirmation: () -> Unit,
    onDenyConfirmation: () -> Unit,
    onRunSelfUpgradeCycle: () -> Unit = {},
    onRollbackEvolution: (String) -> Unit = {},
    onTriggerKnowledgeSync: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var memoryQuery by remember { mutableStateOf("") }
    var skillUrlInput by remember { mutableStateOf("") }
    var verifyPortInput by remember { mutableStateOf("8080") }
    var inspectedDiffSnapshot by remember { mutableStateOf<SkillEvolutionSnapshot?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("agent_inspector_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Autonomous Coding Agent Inspector",
                style = MaterialTheme.typography.titleLarge,
            )

            // Approval Pause Gate
            pendingConfirmation?.let { conf ->
                Card(
                    modifier = Modifier.fillMaxWidth().testTag("inspector_approval_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Paused for Confirmation: ${conf.title}", style = MaterialTheme.typography.titleSmall)
                        Text("${conf.reason}\nTarget: ${conf.commandOrTarget}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onApproveConfirmation) { Text("Approve Action") }
                            OutlinedButton(onClick = onDenyConfirmation) { Text("Deny") }
                        }
                    }
                }
            }

            // 1. Live Antigravity TaskPlan & Review Notes
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_plan_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Live TaskPlan", style = MaterialTheme.typography.titleMedium)
                    }
                    val plan = inspectorState.activePlan
                    if (plan == null) {
                        Text("No active plan yet. Send a coding prompt to initialize TaskPlan.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("${plan.workflowApproach.label} • ${plan.goalSummary}", style = MaterialTheme.typography.labelMedium)
                        plan.items.forEachIndexed { idx, item ->
                            val detailSuffix = if (item.detail.isNotBlank()) " — ${item.detail}" else ""
                            Text(
                                "${idx + 1}. ${item.status.marker} ${item.title}$detailSuffix",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (inspectorState.reviewNotes.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("Post-Edit Review:", style = MaterialTheme.typography.labelMedium)
                        inspectorState.reviewNotes.takeLast(4).forEach { note ->
                            Text("• $note", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // 1b. AI Evolution & Performance Panel
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_evolution_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Upgrade, contentDescription = "AI Evolution", modifier = Modifier.size(18.dp))
                            Text("AI Evolution & Performance", style = MaterialTheme.typography.titleMedium)
                        }
                        Button(
                            onClick = onRunSelfUpgradeCycle,
                            modifier = Modifier.testTag("inspector_run_self_upgrade_btn"),
                        ) {
                            Text("Run Self-Upgrade Cycle")
                        }
                    }
                    val metrics = inspectorState.performanceMetrics
                    Text(
                        "First-Pass Rate: ${"%.1f".format(metrics.firstPassSuccessRatePct)}% (${metrics.firstPassSuccessCount}/${metrics.totalTasks}) • Learned Skills: ${inspectorState.learnedSkillsCount}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.testTag("evolution_metrics_summary"),
                    )
                    Text(
                        "Self-Healing Retries: ${metrics.totalSelfHealingRetries} • Rollbacks/Corrections: ${metrics.userCorrectionsOrRollbacks}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (inspectorState.lastEvolutionSummary.isNotBlank()) {
                        Text(
                            inspectorState.lastEvolutionSummary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            inspectorState.lastBackgroundSyncNote.ifBlank { "Wi-Fi ETag background refresh enabled" },
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onTriggerKnowledgeSync,
                            modifier = Modifier.testTag("inspector_sync_knowledge_btn"),
                        ) {
                            Text("Sync Cache")
                        }
                    }
                    if (metrics.weakSpots.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Text("Detected Weak Spots:", style = MaterialTheme.typography.labelMedium)
                        metrics.weakSpots.take(3).forEach { ws ->
                            Text(
                                "• ${ws.category} (fails=${ws.failureCount}, retries=${ws.retryCount}): ${ws.lastErrorSummary}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (inspectorState.evolutionHistory.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Column(
                            modifier = Modifier.fillMaxWidth().testTag("evolution_history_section"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Evolution History & Rollback:", style = MaterialTheme.typography.labelMedium)
                            inspectorState.evolutionHistory.take(5).forEach { snap ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "${snap.skillId} v${snap.version} • ${snap.diffSummary}${if (snap.rolledBack) " [ROLLED BACK]" else ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        "${snap.triggerReason} • ${snap.sanityCheckNotes}",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = { inspectedDiffSnapshot = snap },
                                            modifier = Modifier.testTag("evolution_inspect_diff_${snap.id}"),
                                        ) {
                                            Text("Inspect Diff")
                                        }
                                        OutlinedButton(
                                            onClick = { onRollbackEvolution(snap.id) },
                                            enabled = !snap.rolledBack,
                                            modifier = Modifier.testTag("evolution_rollback_${snap.id}"),
                                        ) {
                                            Text(if (snap.rolledBack) "Rolled Back" else "Rollback")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Gradle & Android SDK Doctor
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_doctor_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Gradle & SDK Doctor", style = MaterialTheme.typography.titleMedium)
                        }
                        Button(
                            onClick = onRunBuildDoctor,
                            modifier = Modifier.testTag("inspector_run_doctor_btn"),
                        ) {
                            Text("Run & Fix")
                        }
                    }
                    val doc = inspectorState.buildDoctorReport
                    if (doc == null) {
                        Text("Tap 'Run & Fix' to inspect JDK, SDK, AGP/Gradle matrix & ARM64 aapt2.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            "Ready=${doc.ready} | ${doc.jdkInfo}\nAGP=${doc.agpVersion} | Gradle=${doc.gradleWrapperVersion} | Arch=${doc.cpuArch}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text("ARM64 aapt2: ${doc.arm64Aapt2Status}", style = MaterialTheme.typography.labelSmall)
                        if (doc.autoFixesApplied.isNotEmpty()) {
                            Text("Auto-fixes: ${doc.autoFixesApplied.joinToString("; ")}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (doc.issues.isNotEmpty()) {
                            Text(
                                "Issues: ${doc.issues.joinToString(" | ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            // 3. Live Browser-Using Verification Snapshot
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_browser_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("BrowserAgentController", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = verifyPortInput,
                            onValueChange = { verifyPortInput = it },
                            label = { Text("Port or localhost URL") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onVerifyBrowser(verifyPortInput) },
                            modifier = Modifier.testTag("inspector_verify_browser_btn"),
                        ) {
                            Text("Verify DOM")
                        }
                    }
                    val snap = inspectorState.browserSnapshot
                    if (snap != null) {
                        Text(
                            "${snap.url} -> HTTP ${snap.httpCode} | Title='${snap.title}' | DOMReady=${snap.domReady}",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (snap.runtimeOverlaysDetected.isNotEmpty()) {
                            Text(
                                "Overlays: ${snap.runtimeOverlaysDetected.joinToString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (snap.consoleErrors.isNotEmpty()) {
                            Text(
                                "Console Errors: ${snap.consoleErrors.take(3).joinToString(" | ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(snap.visibleTextPreview.take(260), style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("No localhost verification snapshot captured yet.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // 4. On-Demand SKILL.md Registry
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_skills_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("On-Demand Coding Skills (${availableSkills.size})", style = MaterialTheme.typography.titleMedium)
                    }
                    val loadedIds = inspectorState.loadedSkills.map { it.id }.toSet()
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        availableSkills.forEach { skill ->
                            val badge = when {
                                skill.isCoreProtected -> " •"
                                skill.isUserLocked -> " *"
                                skill.isEvolved -> " v${skill.version}"
                                else -> ""
                            }
                            FilterChip(
                                selected = skill.id in loadedIds,
                                onClick = { onLoadSkill(skill.id) },
                                label = { Text("${skill.id}$badge", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = skillUrlInput,
                            onValueChange = { skillUrlInput = it },
                            label = { Text("Import GitHub SKILL.md URL") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("inspector_import_skill_input"),
                        )
                        OutlinedButton(
                            onClick = {
                                if (skillUrlInput.isNotBlank()) {
                                    onImportSkillUrl(skillUrlInput.trim())
                                    skillUrlInput = ""
                                }
                            },
                            modifier = Modifier.testTag("inspector_import_skill_btn"),
                        ) {
                            Text("Import")
                        }
                    }
                }
            }

            // 5. 3-Layer Persistent Memory & Knowledge Graph
            Card(
                modifier = Modifier.fillMaxWidth().testTag("inspector_memory_section"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("3-Layer Memory & Knowledge Graph", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = memoryQuery,
                            onValueChange = { memoryQuery = it },
                            label = { Text("Search observations & graph") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("inspector_memory_search_input"),
                        )
                        AssistChip(
                            onClick = { onQueryMemory(memoryQuery) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Search") },
                            modifier = Modifier.testTag("inspector_memory_search_btn"),
                        )
                    }
                    if (inspectorState.graphHits.isNotEmpty()) {
                        Text("Knowledge Graph (L3):", style = MaterialTheme.typography.labelMedium)
                        inspectorState.graphHits.take(4).forEach { edge ->
                            Text(
                                "• ${edge.fromNode} -[${edge.relation}]-> ${edge.toNode} (${edge.rationale})",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (inspectorState.memoryHits.isNotEmpty()) {
                        Text("Observations & User Prefs (L1/L2):", style = MaterialTheme.typography.labelMedium)
                        inspectorState.memoryHits.take(5).forEach { obs ->
                            Text(
                                "• [${obs.layer.label}] ${obs.summary}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        Text("No memory observations recorded yet.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // 6. Background Processes & Recent Tool Calls
            if (inspectorState.backgroundProcesses.isNotEmpty() || recentSteps.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth().testTag("inspector_processes_section"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Background Processes & Live Tool Trace", style = MaterialTheme.typography.titleMedium)
                        inspectorState.backgroundProcesses.forEach { proc ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${proc.processId}: ${if (proc.isRunning) "RUNNING" else "EXITED"} `${proc.command}`",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                if (proc.isRunning) {
                                    OutlinedButton(onClick = { onStopBackgroundProcess(proc.processId) }) {
                                        Icon(Icons.Rounded.Stop, contentDescription = "Stop process", modifier = Modifier.size(14.dp))
                                        Text(" Stop")
                                    }
                                }
                            }
                        }
                        recentSteps.takeLast(5).forEach { step ->
                            Text("[#${step.stepIndex} ${step.toolName}] ${step.detail.take(120)}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    inspectedDiffSnapshot?.let { snap ->
        AlertDialog(
            onDismissRequest = { inspectedDiffSnapshot = null },
            modifier = Modifier.testTag("evolution_diff_dialog"),
            title = { Text("Skill Diff: ${snap.skillId} v${snap.version}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("${snap.triggerReason} (${snap.appliedByEngine})", style = MaterialTheme.typography.labelMedium)
                    Text(snap.sanityCheckNotes, style = MaterialTheme.typography.labelSmall)
                    if (snap.previousMarkdown.isNotBlank()) {
                        Text("Previous SKILL.md:", style = MaterialTheme.typography.labelMedium)
                        Text(snap.previousMarkdown.take(1800), style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("Previous SKILL.md: (New evolved skill created)", style = MaterialTheme.typography.labelSmall)
                    }
                    HorizontalDivider()
                    Text("New SKILL.md:", style = MaterialTheme.typography.labelMedium)
                    Text(snap.newMarkdown.take(2400), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                if (!snap.rolledBack) {
                    Button(
                        onClick = {
                            onRollbackEvolution(snap.id)
                            inspectedDiffSnapshot = null
                        },
                        modifier = Modifier.testTag("evolution_dialog_rollback_btn"),
                    ) { Text("Rollback") }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { inspectedDiffSnapshot = null }) { Text("Close") }
            },
        )
    }
}
