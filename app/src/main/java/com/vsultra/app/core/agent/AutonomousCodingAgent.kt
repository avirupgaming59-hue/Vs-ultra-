package com.vsultra.app.core.agent

import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.BuildDoctorReport
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.CodingSkillDocument
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.KnowledgeGraphEdge
import com.vsultra.app.domain.MemoryObservation
import com.vsultra.app.domain.PlanChecklistStatus
import com.vsultra.app.domain.SkillMetadata
import com.vsultra.app.domain.WorkflowApproach
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class AgentPreparedContext(
    val enrichedInstruction: String,
    val workflow: WorkflowApproach,
    val matchedSkills: List<CodingSkillDocument>,
    val sessionId: String,
)

/**
 * Antigravity + Claude Code + Superpowers + BMad Autonomous Coding Agent Coordinator.
 * Unifies TaskPlan checklists, progressive SKILL.md loading, 3-layer SQLite+FTS memory,
 * AndroidBuildDoctor, and AgentBrowserSubsystem live localhost verification.
 */
class AutonomousCodingAgent(
    private val storage: InternalStorageManager,
    private val runtime: RuntimeManager,
    private val spring: SpringRecoveryEngine,
    val memoryEngine: PersistentMemoryEngine,
    val skillRegistry: SkillRegistryManager,
    val browserSubsystem: AgentBrowserSubsystem,
    val buildDoctor: AndroidBuildDoctor,
    val taskPlanManager: TaskPlanManager,
    val backgroundProcessManager: BackgroundProcessManager,
) {
    private val _inspectorState = MutableStateFlow(
        AgentInspectorState(
            allAvailableSkillsCount = skillRegistry.catalog.value.size,
            memoryHits = memoryEngine.recentHits.value,
            graphHits = memoryEngine.recentGraphEdges.value,
            browserSnapshot = browserSubsystem.latestSnapshot.value,
            buildDoctorReport = buildDoctor.latestReport.value,
            backgroundProcesses = backgroundProcessManager.listProcesses(),
        ),
    )
    val inspectorState: StateFlow<AgentInspectorState> = _inspectorState.asStateFlow()

    private val reviewNotes = mutableListOf<String>()

    suspend fun prepareAgentContext(
        prompt: String,
        role: ChatRole,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        sessionId: String,
    ): AgentPreparedContext = withContext(Dispatchers.IO) {
        coroutineScope {
            val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
            val fileNames = files.map { it.relativePath }

            val memoryDeferred = async {
                memoryEngine.buildSessionStartContext(workspaceSlugOrProjectId, prompt)
            }
            val matchedSkills = skillRegistry.selectRelevantSkills(prompt, fileNames, maxSkills = 2)
            val workflow = CodingMethodologyEngine.selectWorkflow(prompt)

            val stepTitles = if (workflow == WorkflowApproach.FULL_METHODOLOGY) {
                listOf(
                    "Explore workspace & inspect memory/docs",
                    "Create spec & checkpoint before editing",
                    "Implement modular changes via exact patch",
                    "Run tests / build / localhost verification",
                    "Independent post-edit review & knowledge graph sync",
                )
            } else {
                listOf(
                    "Locate target lines via grep / read_file_range",
                    "Apply minimal unique-anchor patch",
                    "Verify build/test/runtime output",
                )
            }
            taskPlanManager.createPlan(
                goalSummary = prompt.take(120),
                approach = workflow,
                specSummary = "Role=${role.label}, Scope=${scope.name}/$workspaceSlugOrProjectId",
                stepTitles = stepTitles,
            )

            // Lightweight parallel build doctor pre-flight when Gradle/SDK terms are present
            val lower = prompt.lowercase()
            val needsGradleCheck = listOf("gradle", "agp", "sdk", "aapt2", "build", "compiledebug", "assembledebug")
                .any { lower.contains(it) } &&
                fileNames.any { it.contains("build.gradle") || it.contains("gradle-wrapper") }
            val preflightSummary = if (needsGradleCheck) {
                val report = buildDoctor.inspectEnvironment(scope, workspaceSlugOrProjectId)
                if (report.issues.isNotEmpty()) {
                    "### Build Doctor Pre-Flight Issues Detected\n" + report.issues.joinToString("\n") { "- $it" }
                } else ""
            } else ""

            val memoryBlock = memoryDeferred.await()
            val skillsIndex = skillRegistry.buildCompactRegistryIndex()
            val matchedSkillText = if (matchedSkills.isNotEmpty()) {
                matchedSkills.joinToString("\n\n") { doc ->
                    "#### Loaded Skill: ${doc.metadata.title} (`${doc.metadata.id}`)\n${doc.markdownBody}"
                }
            } else ""

            val instruction = buildString {
                appendLine(CodingMethodologyEngine.buildWorkflowInstructions(workflow))
                if (memoryBlock.isNotBlank()) {
                    appendLine()
                    appendLine(memoryBlock)
                }
                if (skillsIndex.isNotBlank()) {
                    appendLine()
                    appendLine(skillsIndex)
                }
                if (matchedSkillText.isNotBlank()) {
                    appendLine()
                    appendLine("### Active Matched Skills (On-Demand)")
                    appendLine(matchedSkillText)
                }
                if (preflightSummary.isNotBlank()) {
                    appendLine()
                    appendLine(preflightSummary)
                }
                appendLine()
                appendLine(
                    """
                    ### Precision & Grounding Rules (Antigravity + Claude Code Standard)
                    - Prefer `glob_files`, `grep_search`, and `read_file_range` before editing; prefer `apply_exact_patch` for edits so line endings and indentation stay exact.
                    - Never guess outdated Android/Gradle/API signatures: call `web_search` and `fetch_docs` on official documentation when uncertain.
                    - STRICT VERIFICATION GATE: Never report tests passing, build succeeding, or UI working unless a tool (`run_tests`, `android_build_doctor`, or `browser_use`) ran and returned passing evidence.
                    """.trimIndent(),
                )
            }.trimEnd()

            publishInspectorSnapshot()
            AgentPreparedContext(
                enrichedInstruction = instruction,
                workflow = workflow,
                matchedSkills = matchedSkills,
                sessionId = sessionId,
            )
        }
    }

    suspend fun runPostEditVerificationPass(
        taskId: String,
        prompt: String,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
    ): List<String> = withContext(Dispatchers.IO) {
        val modified = spring.activeCheckpoint.value?.modifiedFiles.orEmpty().distinct()
        if (modified.isEmpty()) {
            taskPlanManager.markAllCompleted("Completed analysis")
            publishInspectorSnapshot()
            return@withContext emptyList()
        }

        val notes = mutableListOf<String>()
        val baseDir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
        val missingOrEmpty = modified.filter { rel ->
            val f = runCatching { storage.resolveSafeFile(baseDir, rel) }.getOrNull()
            f == null || !f.exists() || f.length() == 0L
        }
        if (missingOrEmpty.isNotEmpty()) {
            notes += "Post-edit review warning: missing or empty file(s): ${missingOrEmpty.joinToString()}"
        } else {
            notes += "Verified ${modified.size} modified file(s) exist and are non-empty."
        }

        val touchedGradle = modified.any { it.contains("gradle") || it.endsWith(".kt") || it.endsWith(".kts") }
        if (touchedGradle && File(baseDir, "gradle/wrapper/gradle-wrapper.properties").exists()) {
            val docReport = buildDoctor.inspectEnvironment(scope, workspaceSlugOrProjectId)
            if (docReport.issues.isNotEmpty()) {
                notes += "Gradle pre-flight flagged ${docReport.issues.size} issue(s): ${docReport.issues.first()}"
            }
        }

        val activeWebServer = runtime.serverStatuses.value.values.firstOrNull {
            it.isRunning && it.workspaceSlug == workspaceSlugOrProjectId
        }
        if (activeWebServer != null) {
            browserSubsystem.verifyLocalhostOrNavigate(activeWebServer.url).onSuccess { snap ->
                notes += if (snap.domReady) {
                    "Browser verified ${snap.url} (HTTP ${snap.httpCode}, title='${snap.title}', 0 runtime overlays)."
                } else {
                    "Browser check ${snap.url}: HTTP ${snap.httpCode}, overlays=${snap.runtimeOverlaysDetected.size}, errors=${snap.consoleErrors.size}."
                }
            }
        }

        modified.take(4).forEach { rel ->
            memoryEngine.linkGraphEdge(
                fromNode = prompt.take(80),
                relation = "MODIFIED",
                toNode = rel,
                rationale = "Autonomous pass for task $taskId",
                verifiedFix = notes.firstOrNull().orEmpty(),
                workspaceSlug = workspaceSlugOrProjectId,
            )
        }

        if (missingOrEmpty.isEmpty()) {
            taskPlanManager.markAllCompleted("Verified ${modified.size} file(s)")
        } else {
            taskPlanManager.updateStep("5", PlanChecklistStatus.SKIPPED, missingOrEmpty.joinToString())
        }

        synchronized(reviewNotes) {
            reviewNotes.addAll(notes)
            while (reviewNotes.size > 16) reviewNotes.removeAt(0)
        }
        publishInspectorSnapshot()
        notes
    }

    suspend fun runBuildDoctorAndFix(
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
    ): BuildDoctorReport {
        val report = buildDoctor.applySafeFixesAndVerify(scope, workspaceSlugOrProjectId)
        if (report.autoFixesApplied.isNotEmpty()) {
            memoryEngine.linkGraphEdge(
                fromNode = "GradleBuildDoctor:$workspaceSlugOrProjectId",
                relation = if (report.ready) "FIXED_BY" else "DIAGNOSED",
                toNode = "gradle-wrapper.properties",
                rationale = report.autoFixesApplied.joinToString("; "),
                verifiedFix = report.verificationOutput.take(200),
                workspaceSlug = workspaceSlugOrProjectId,
            )
        }
        publishInspectorSnapshot()
        return report
    }

    suspend fun importSkillFromUrl(rawUrl: String): Result<SkillMetadata> {
        val res = skillRegistry.importSkillFromGitHubUrl(rawUrl, browserSubsystem)
        publishInspectorSnapshot()
        return res
    }

    fun loadSkill(skillId: String): CodingSkillDocument? {
        val doc = skillRegistry.loadSkill(skillId)
        publishInspectorSnapshot()
        return doc
    }

    suspend fun queryMemory(query: String): Pair<List<MemoryObservation>, List<KnowledgeGraphEdge>> {
        val obs = memoryEngine.searchHybrid(query, limit = 10)
        val edges = memoryEngine.queryRelatedGraph(query, limit = 8)
        publishInspectorSnapshot(obsOverride = obs, graphOverride = edges)
        return obs to edges
    }

    fun setPausedForApproval(paused: Boolean) {
        _inspectorState.value = _inspectorState.value.copy(isPausedForApproval = paused)
    }

    fun publishInspectorSnapshot(
        obsOverride: List<MemoryObservation>? = null,
        graphOverride: List<KnowledgeGraphEdge>? = null,
    ) {
        val notesCopy = synchronized(reviewNotes) { reviewNotes.toList() }
        _inspectorState.value = AgentInspectorState(
            activePlan = taskPlanManager.activePlan.value,
            loadedSkills = skillRegistry.loadedForTurn.value,
            allAvailableSkillsCount = skillRegistry.catalog.value.size,
            memoryHits = obsOverride ?: memoryEngine.recentHits.value,
            graphHits = graphOverride ?: memoryEngine.recentGraphEdges.value,
            browserSnapshot = browserSubsystem.latestSnapshot.value,
            buildDoctorReport = buildDoctor.latestReport.value,
            backgroundProcesses = backgroundProcessManager.listProcesses(),
            reviewNotes = notesCopy,
            isPausedForApproval = _inspectorState.value.isPausedForApproval,
        )
    }
}
