package com.vsultra.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vsultra.app.core.ai.KnowledgeDocs
import com.vsultra.app.core.ai.ModelCapabilityRegistry
import com.vsultra.app.domain.AgentExecutionStep
import com.vsultra.app.domain.AiExecutionMode
import com.vsultra.app.domain.ChatMessage
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.PendingToolConfirmation
import com.vsultra.app.domain.SpringCheckpoint
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.components.AgentInspectorBottomSheet
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.ui.workspace.VsCodeWorkspaceActivity
import com.vsultra.app.viewmodel.VsUltraViewModel

@Composable
fun AiChatScreen(
    viewModel: VsUltraViewModel,
    messages: List<ChatMessage>,
    activeRole: ChatRole,
    executionMode: AiExecutionMode,
    selectedModelId: String,
    isStreaming: Boolean,
    agentSteps: List<AgentExecutionStep>,
    pendingConfirmation: PendingToolConfirmation?,
    interruptedSpring: SpringCheckpoint?,
    onOpenKnowledgeHub: () -> Unit = {},
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current
    var input by remember { mutableStateOf("") }
    var useInternalScope by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }
    var showByokDialog by remember { mutableStateOf(false) }
    var showInspectorSheet by remember { mutableStateOf(false) }
    val byokConfig by viewModel.byokConfig.collectAsStateWithLifecycle()
    val localCodeServerSession by viewModel.localCodeServerSession.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val analyzedModels by viewModel.analyzedModels.collectAsStateWithLifecycle()
    val lastRoutingDecision by viewModel.lastRoutingDecision.collectAsStateWithLifecycle()
    val inspectorState by viewModel.inspectorState.collectAsStateWithLifecycle()
    val availableSkills by viewModel.availableSkills.collectAsStateWithLifecycle()

    val quickPrompts = listOf(
        "Security audit",
        "Why was Rust created vs Go",
        "FastAPI React full-stack pattern",
        "Create a localhost workspace",
        "Active workspace",
        "Index symbols",
        "Diagnose runtime errors",
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChatRole.entries.forEach { role ->
                FilterChip(
                    selected = activeRole == role,
                    onClick = { viewModel.setChatRole(role) },
                    label = { Text(role.label) },
                )
            }
            AssistChip(
                onClick = { showInspectorSheet = true },
                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = {
                    val doneCount = inspectorState.activePlan?.items?.count { it.status.name == "DONE" } ?: 0
                    val totalCount = inspectorState.activePlan?.items?.size ?: 0
                    Text(if (totalCount > 0) "Inspector ($doneCount/$totalCount)" else "Inspector")
                },
                modifier = Modifier.testTag("ai_open_inspector_button"),
            )
            AssistChip(
                onClick = onOpenKnowledgeHub,
                leadingIcon = { Icon(Icons.Rounded.Book, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text("Brain (67)") },
                modifier = Modifier.testTag("open_knowledge_hub_chip"),
            )
            AssistChip(
                onClick = { showKbDialog = true },
                leadingIcon = { Icon(Icons.Rounded.Book, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text("KB & Tools") },
            )
            AssistChip(
                onClick = { showByokDialog = true },
                leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text("API / BYOK") },
            )
            AssistChip(
                onClick = {
                    viewModel.launchLocalCodeServerWorkspace(8080, WorkspaceHubMode.AI_LOCALHOST) { session ->
                        context.startActivity(
                            VsCodeWorkspaceActivity.createIntent(
                                context = context,
                                url = session.workbenchUrl,
                                mode = WorkspaceHubMode.AI_LOCALHOST,
                                workspaceSlug = session.workspaceSlug,
                                title = "AI Localhost :${session.port}",
                                desktopUserAgent = settings.desktopUserAgentEnabled,
                                localHttpReady = session.httpReady,
                                startupDiagnostics = session.startupDiagnostics,
                                launchCommand = session.launchCommand,
                                fallbackPreviewUrl = session.fallbackPreviewUrl,
                            ),
                        )
                    }
                },
                leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text("AI VS Code Hub") },
            )
            if (messages.isNotEmpty()) {
                AssistChip(
                    onClick = { viewModel.clearChatHistory() },
                    leadingIcon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text("Clear") },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiExecutionMode.entries.forEach { mode ->
                FilterChip(
                    selected = executionMode == mode,
                    onClick = { viewModel.setAiMode(mode) },
                    label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                )
            }
            ModelCapabilityRegistry.models.forEach { model ->
                FilterChip(
                    selected = selectedModelId == model.id,
                    onClick = { viewModel.setSelectedModel(model.id) },
                    label = { Text(model.displayName, style = MaterialTheme.typography.labelSmall) },
                )
            }
            analyzedModels.take(8).forEach { profile ->
                FilterChip(
                    selected = selectedModelId == profile.model.id,
                    onClick = { viewModel.setSelectedModel(profile.model.id) },
                    label = {
                        Text(
                            "${profile.model.id} (${profile.model.pricing.label})",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
            }
            FilterChip(
                selected = useInternalScope,
                onClick = { useInternalScope = !useInternalScope },
                label = {
                    Text(
                        if (useInternalScope) "Target: AI Internal" else "Target: User Workspace",
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
            )
        }

        lastRoutingDecision?.let { decision ->
            Text(
                "Smart Router: ${decision.selectedModelId} (${decision.selectedProviderSlot.displayTitle} • ${decision.targetCategory.label} • ${decision.pricingTier.label})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // Spring Context Recovery Prompt when previous interrupted session exists
        interruptedSpring?.let { cp ->
            Card(
                modifier = Modifier.fillMaxWidth().testTag("spring_recovery_banner"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Restore, contentDescription = null)
                        Text("Spring Context Recovery Ready", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Interrupted task '${cp.taskSummary}' at '${cp.currentStep}' (${cp.completedIdempotencyKeys.size} completed steps preserved).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.resumeSpringRecovery() }, modifier = Modifier.testTag("spring_resume_button")) {
                            Text("Resume Cleanly")
                        }
                        OutlinedButton(onClick = { viewModel.dismissSpringRecovery() }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }

        pendingConfirmation?.let { conf ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(conf.title, style = MaterialTheme.typography.titleMedium)
                    Text("${conf.reason}\nTarget: ${conf.commandOrTarget}", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.confirmPendingTool() }) { Text("Approve") }
                        OutlinedButton(onClick = { viewModel.denyPendingTool() }) { Text("Deny") }
                    }
                }
            }
        }

        localCodeServerSession?.let { session ->
            Card(
                modifier = Modifier.fillMaxWidth().testTag("ai_localhost_ready_banner"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("AI Localhost Workspace :${session.port}", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "${session.workbenchUrl} • ${if (session.isCodeServerBinaryRunning) "Listening" else session.hostFwdSpec}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Button(
                        onClick = {
                            context.startActivity(
                                VsCodeWorkspaceActivity.createIntent(
                                    context = context,
                                    url = session.workbenchUrl,
                                    mode = WorkspaceHubMode.AI_LOCALHOST,
                                    workspaceSlug = session.workspaceSlug,
                                    title = "AI Localhost :${session.port}",
                                    desktopUserAgent = settings.desktopUserAgentEnabled,
                                ),
                            )
                        },
                        modifier = Modifier.testTag("ai_open_vscode_hub_button"),
                    ) {
                        Text("Open Hub")
                    }
                }
            }
        }

        if (agentSteps.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = extra.surfaceContainer)) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Agent Tool Execution Trace", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                    agentSteps.takeLast(4).forEach { s ->
                        Text("[#${s.stepIndex} ${s.toolName}] ${s.detail}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (messages.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("VS Ultra Autonomous Dev Agent", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Powered by Firebase AI Logic + App Check + 20 workspace-scoped tools + Offline Workspace Assistant.",
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.textMuted,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                quickPrompts.forEach { qp ->
                                    AssistChip(onClick = { viewModel.sendChatPrompt(qp, if (useInternalScope) EnvironmentScope.INTERNAL_AI else EnvironmentScope.USER_FACING) }, label = { Text(qp) })
                                }
                            }
                        }
                    }
                }
            } else {
                items(messages, key = { it.id }) { msg ->
                    val isUser = msg.role == "user"
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                if (isUser) "You" else "${msg.modelName.ifBlank { "Assistant" }}${if (msg.isStreaming) " • streaming..." else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                            Text(
                                msg.content.ifBlank { "..." },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (msg.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Ask ${activeRole.label} (${executionMode.label})...") },
                modifier = Modifier.weight(1f).testTag("ai_chat_input"),
                maxLines = 3,
            )
            if (isStreaming) {
                Button(onClick = { viewModel.stopChatStream() }) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop AI stream")
                }
            } else {
                Button(
                    onClick = {
                        val scope = if (useInternalScope) EnvironmentScope.INTERNAL_AI else EnvironmentScope.USER_FACING
                        val text = input.trim()
                        if (text.isNotEmpty()) {
                            input = ""
                            viewModel.sendChatPrompt(text, scope)
                        }
                    },
                    modifier = Modifier.testTag("ai_chat_send_button"),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send prompt")
                }
            }
        }
    }

    if (showByokDialog) {
        var baseUrl by remember(byokConfig.baseUrl) { mutableStateOf(byokConfig.baseUrl.ifBlank { "https://api.openai.com/v1" }) }
        var apiKey by remember(byokConfig.apiKey) { mutableStateOf(byokConfig.apiKey) }
        var modelName by remember(byokConfig.modelName) { mutableStateOf(byokConfig.modelName.ifBlank { "gpt-4o" }) }
        AlertDialog(
            onDismissRequest = { showByokDialog = false },
            title = { Text("Custom / Local LLM (BYOK)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Connect OpenAI, OpenRouter, Ollama (http://127.0.0.1:11434/v1), or any OpenAI-compatible API. Stored encrypted on device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.textMuted,
                    )
                    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL (ending before /chat/completions)") }, singleLine = true)
                    OutlinedTextField(value = modelName, onValueChange = { modelName = it }, label = { Text("Model Name") }, singleLine = true)
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.saveByokConfig(baseUrl, apiKey, modelName)
                    viewModel.setSelectedModel("custom-byok")
                    showByokDialog = false
                }) { Text("Save & Use") }
            },
            dismissButton = { OutlinedButton(onClick = { showByokDialog = false }) { Text("Cancel") } },
        )
    }

    if (showKbDialog) {
        AlertDialog(
            onDismissRequest = { showKbDialog = false },
            title = { Text("VS Ultra Architecture & Tool Knowledge") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    KnowledgeDocs.developmentTopics.forEach { (title, summary) ->
                        Text(title, style = MaterialTheme.typography.labelLarge)
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = extra.textMuted)
                    }
                    Spacer(Modifier.size(4.dp))
                    Text("Quick Workspace Tool Invoke:", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { viewModel.invokeToolQuick("inspect_workspace"); showKbDialog = false }) {
                            Text("Inspect")
                        }
                        OutlinedButton(onClick = { viewModel.invokeToolQuick("inspect_ports"); showKbDialog = false }) {
                            Text("Ports")
                        }
                    }
                }
            },
            confirmButton = { OutlinedButton(onClick = { showKbDialog = false }) { Text("Close") } },
        )
    }

    if (showInspectorSheet) {
        val activeScope = if (useInternalScope) EnvironmentScope.INTERNAL_AI else EnvironmentScope.USER_FACING
        AgentInspectorBottomSheet(
            inspectorState = inspectorState,
            availableSkills = availableSkills,
            recentSteps = agentSteps,
            pendingConfirmation = pendingConfirmation,
            onDismiss = { showInspectorSheet = false },
            onRunBuildDoctor = { viewModel.runBuildDoctorAndFix(activeScope) },
            onVerifyBrowser = { target -> viewModel.verifyLocalhostWithBrowser(target) },
            onLoadSkill = { id -> viewModel.loadSkillManually(id) },
            onImportSkillUrl = { url -> viewModel.importCustomSkillFromGitHub(url) },
            onQueryMemory = { q -> viewModel.queryAgentMemory(q) },
            onStopBackgroundProcess = { pid -> viewModel.stopBackgroundProcess(pid) },
            onApproveConfirmation = { viewModel.confirmPendingTool() },
            onDenyConfirmation = { viewModel.denyPendingTool() },
            onRunSelfUpgradeCycle = { viewModel.runSelfUpgradeCycle() },
            onRollbackEvolution = { snapshotId -> viewModel.rollbackSkillEvolution(snapshotId) },
            onTriggerKnowledgeSync = { viewModel.triggerBackgroundKnowledgeSync(requireWifi = false) },
        )
    }
}
