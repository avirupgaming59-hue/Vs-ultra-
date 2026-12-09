package com.vsultra.app.core.agent

import com.vsultra.app.core.knowledge.GitHubKnowledgeEngine
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.runtime.WorkbenchVerifier
import com.vsultra.app.core.spring.SpringRecoveryEngine
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.domain.AgentInspectorState
import com.vsultra.app.domain.AgentPerformanceMetrics
import com.vsultra.app.domain.BuildDoctorReport
import com.vsultra.app.domain.ChatRole
import com.vsultra.app.domain.CodingSkillDocument
import com.vsultra.app.domain.EngineOrigin
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.KnowledgeGraphEdge
import com.vsultra.app.domain.MemoryObservation
import com.vsultra.app.domain.PlanChecklistStatus
import com.vsultra.app.domain.SelfUpgradeCycleResult
import com.vsultra.app.domain.SkillMetadata
import com.vsultra.app.domain.WorkbenchKind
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
    val recalledLessonCount: Int = 0,
    val sharedBrainSummary: String = "",
    val sessionId: String,
)

/**
 * Antigravity + Claude Code + Superpowers + BMad Autonomous Coding Agent Coordinator.
 * Unifies TaskPlan checklists, progressive SKILL.md loading across all 67 seed repos,
 * 3-layer SQLite+FTS memory, AndroidBuildDoctor, AgentBrowserSubsystem, Security/Language
 * auditing, AgentPerformanceTracker, and SelfEvolutionEngine.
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
    val knowledgeEngine: GitHubKnowledgeEngine? = null,
    val performanceTracker: AgentPerformanceTracker? = null,
    val selfEvolutionEngine: SelfEvolutionEngine? = null,
) {
    private val _inspectorState = MutableStateFlow(
        AgentInspectorState(
            allAvailableSkillsCount = skillRegistry.catalog.value.size,
            memoryHits = memoryEngine.recentHits.value,
            graphHits = memoryEngine.recentGraphEdges.value,
            browserSnapshot = browserSubsystem.latestSnapshot.value,
            buildDoctorReport = buildDoctor.latestReport.value,
            backgroundProcesses = backgroundProcessManager.listProcesses(),
            performanceMetrics = performanceTracker?.metrics?.value ?: AgentPerformanceMetrics(),
            learnedSkillsCount = selfEvolutionEngine?.getLearnedSkillsCount() ?: 0,
            evolutionHistory = selfEvolutionEngine?.evolutionHistory?.value.orEmpty(),
            lastEvolutionSummary = selfEvolutionEngine?.lastCycleSummary?.value.orEmpty(),
        ),
    )
    val inspectorState: StateFlow<AgentInspectorState> = _inspectorState.asStateFlow()

    private val reviewNotes = mutableListOf<String>()

    @Volatile
    private var lastBackgroundSyncNote: String = ""

    suspend fun prepareAgentContext(
        prompt: String,
        role: ChatRole,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        sessionId: String,
    ): AgentPreparedContext = withContext(Dispatchers.IO) {
        coroutineScope {
            knowledgeEngine?.initialize()
            selfEvolutionEngine?.initialize()

            val files = storage.listWorkspaceFiles(scope, workspaceSlugOrProjectId)
            val fileNames = files.map { it.relativePath }

            val memoryDeferred = async {
                memoryEngine.buildSessionStartContext(workspaceSlugOrProjectId, prompt)
            }
            val graphDeferred = async {
                memoryEngine.queryRelatedGraph(prompt.ifBlank { workspaceSlugOrProjectId }, limit = 6)
            }
            val matchedSkills = skillRegistry.selectRelevantSkills(prompt, fileNames, maxSkills = 4)
            val workflow = CodingMethodologyEngine.selectWorkflow(prompt)

            val sharedBrainBlock = runCatching {
                knowledgeEngine?.buildSharedBrainPromptBlock(
                    query = prompt,
                    workspaceFileNames = fileNames,
                ).orEmpty()
            }.getOrDefault("")

            val stepTitles = if (workflow == WorkflowApproach.FULL_METHODOLOGY) {
                listOf(
                    "Explore workspace & inspect memory/skills/brain",
                    "Create spec & checkpoint before editing",
                    "Implement modular changes via exact patch",
                    "Run tests / build / security / VS Code verification",
                    "Independent post-edit review, telemetry & skill evolution",
                )
            } else {
                listOf(
                    "Locate target lines & recall past bug-to-fix lessons",
                    "Apply minimal unique-anchor patch",
                    "Verify build/test/security/runtime output",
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
            val graphLessons = graphDeferred.await()
            val weakSpots = performanceTracker?.getTopWeakSpots(limit = 3).orEmpty()
            val skillsIndex = skillRegistry.buildCompactRegistryIndex()
            val matchedSkillText = if (matchedSkills.isNotEmpty()) {
                matchedSkills.joinToString("\n\n") { doc ->
                    val badge = if (doc.metadata.isEvolved) " [SELF-LEARNED v${doc.metadata.version}]" else ""
                    "#### Loaded Skill: ${doc.metadata.title} (`${doc.metadata.id}`)$badge\n${doc.markdownBody}"
                }
            } else ""

            val instruction = buildString {
                appendLine(CodingMethodologyEngine.buildWorkflowInstructions(workflow))
                if (sharedBrainBlock.isNotBlank()) {
                    appendLine()
                    appendLine(sharedBrainBlock)
                }
                if (memoryBlock.isNotBlank()) {
                    appendLine()
                    appendLine(memoryBlock)
                }
                if (weakSpots.isNotEmpty()) {
                    appendLine()
                    appendLine("### Known Weak Spots (Guard Against Past Retries)")
                    weakSpots.forEach { ws ->
                        appendLine("- `${ws.category}` (failures=${ws.failureCount}, retries=${ws.retryCount}): ${ws.lastErrorSummary}")
                    }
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
                    - STRICT VERIFICATION GATE: Never report tests passing, build succeeding, or UI working unless a tool (`run_tests`, `android_build_doctor`, `security_audit_workspace`, or `browser_use`) ran and returned passing evidence.
                    """.trimIndent(),
                )
            }.trimEnd()

            publishInspectorSnapshot()
            AgentPreparedContext(
                enrichedInstruction = instruction,
                workflow = workflow,
                matchedSkills = matchedSkills,
                recalledLessonCount = graphLessons.size,
                sharedBrainSummary = sharedBrainBlock,
                sessionId = sessionId,
            )
        }
    }

    suspend fun runPostEditVerificationPass(
        taskId: String,
        prompt: String,
        scope: EnvironmentScope,
        workspaceSlugOrProjectId: String,
        engineOrigin: EngineOrigin = EngineOrigin.ONLINE,
        activeWorkbenchUrl: String? = null,
        activeWorkbenchKind: WorkbenchKind? = null,
        errorObservedAndFixed: String? = null,
    ): List<String> = withContext(Dispatchers.IO) {
        val modified = spring.activeCheckpoint.value?.modifiedFiles.orEmpty().distinct()
        val notes = mutableListOf<String>()
        val baseDir = storage.baseDirFor(scope, workspaceSlugOrProjectId)
        val missingOrEmpty = if (modified.isNotEmpty()) {
            modified.filter { rel ->
                val f = runCatching { storage.resolveSafeFile(baseDir, rel) }.getOrNull()
                f == null || !f.exists() || f.length() == 0L
            }
        } else {
            emptyList()
        }

        if (modified.isNotEmpty()) {
            if (missingOrEmpty.isNotEmpty()) {
                notes += "Post-edit review warning: missing or empty file(s): ${missingOrEmpty.joinToString()}"
            } else {
                notes += "Verified ${modified.size} modified file(s) exist and are non-empty."
            }
        }

        val touchedGradle = modified.any { it.contains("gradle") || it.endsWith(".kt") || it.endsWith(".kts") } ||
            prompt.contains("gradle", ignoreCase = true)
        var buildHealthy = true
        if (touchedGradle && File(baseDir, "gradle/wrapper/gradle-wrapper.properties").exists()) {
            val docReport = buildDoctor.inspectEnvironment(scope, workspaceSlugOrProjectId)
            if (docReport.issues.isNotEmpty()) {
                buildHealthy = false
                notes += "Gradle pre-flight flagged ${docReport.issues.size} issue(s): ${docReport.issues.first()}"
            } else {
                notes += "Gradle/SDK Doctor pre-flight healthy (${docReport.gradleWrapperVersion})."
            }
        }

        // Security & language audit gate on modified or security-sensitive tasks
        var securityHealthy = true
        if (modified.isNotEmpty() || prompt.contains("security", ignoreCase = true) || prompt.contains("audit", ignoreCase = true)) {
            val audit = runCatching {
                knowledgeEngine?.runSecurityAndLanguageAudit(scope, workspaceSlugOrProjectId)
            }.getOrNull()
            if (audit != null) {
                val criticalOrHigh = audit.findings.filter { it.severity == "CRITICAL" || it.severity == "HIGH" }
                if (criticalOrHigh.isNotEmpty()) {
                    securityHealthy = false
                    val top = criticalOrHigh.first()
                    notes += "Security gate flagged ${criticalOrHigh.size} CRITICAL/HIGH finding(s): ${top.cwe} at ${top.relativePath}:${top.lineNumber}."
                } else {
                    notes += "Security audit passed (${audit.filesScanned} file(s), 0 CRITICAL/HIGH)."
                }
            }
        }

        // Verify active localhost dev server OR active official VS Code endpoint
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
        } else if (!activeWorkbenchUrl.isNullOrBlank() && activeWorkbenchKind != null) {
            val probe = WorkbenchVerifier.verifyEndpoint(activeWorkbenchUrl, activeWorkbenchKind)
            notes += "VS Code verify (${activeWorkbenchKind.name}): verified=${probe.verified} (${probe.detectedSignature})."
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

        val allChecksClean = missingOrEmpty.isEmpty() && buildHealthy && securityHealthy
        if (modified.isEmpty() && notes.isEmpty()) {
            taskPlanManager.markAllCompleted("Completed analysis")
        } else if (allChecksClean) {
            taskPlanManager.markAllCompleted(notes.firstOrNull() ?: "Verified")
        } else {
            taskPlanManager.updateStep("5", PlanChecklistStatus.SKIPPED, notes.joinToString(" | ").take(120))
        }

        // Record anonymous telemetry & trigger automatic post-task evolution if a novel error was solved
        val appliedSkillIds = skillRegistry.loadedForTurn.value.map { it.id }
        val sig = errorObservedAndFixed?.takeIf { it.isNotBlank() }.orEmpty()
        performanceTracker?.recordTaskOutcome(
            taskId = taskId,
            engineOrigin = engineOrigin,
            prompt = prompt,
            succeeded = allChecksClean,
            explicitErrorSignature = sig,
            appliedSkillIds = appliedSkillIds,
        )
        if (!errorObservedAndFixed.isNullOrBlank() && allChecksClean && selfEvolutionEngine != null) {
            selfEvolutionEngine.learnFromSolvedError(
                errorSignature = errorObservedAndFixed,
                fixSummary = notes.firstOrNull() ?: "Verified autonomous resolution",
                verificationCommand = "run_tests / android_build_doctor / security_audit_workspace",
                engineLabel = engineOrigin.name,
            ).onSuccess { snap ->
                notes += "Self-Evolution learned `${snap.skillId}` v${snap.version}."
            }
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
            if (report.ready) {
                selfEvolutionEngine?.learnFromSolvedError(
                    errorSignature = "Gradle/SDK mismatch: ${report.autoFixesApplied.first()}",
                    fixSummary = report.autoFixesApplied.joinToString("; "),
                    verificationCommand = "android_build_doctor(action=\"fix_and_verify\")",
                    frameworkOrCategory = "gradle-android",
                    engineLabel = "BUILD_DOCTOR",
                )
            }
        }
        publishInspectorSnapshot()
        return report
    }

    suspend fun runSelfUpgradeCycle(engineLabel: String = "MANUAL"): SelfUpgradeCycleResult {
        val engine = selfEvolutionEngine
            ?: return SelfUpgradeCycleResult(0, 0, emptyList(), "SelfEvolutionEngine not configured.")
        val res = engine.runSelfUpgradeCycle(engineLabel)
        publishInspectorSnapshot()
        return res
    }

    suspend fun rollbackEvolutionSnapshot(snapshotId: String): Result<String> {
        val engine = selfEvolutionEngine
            ?: return Result.failure(IllegalStateException("SelfEvolutionEngine not configured."))
        val res = engine.rollbackSnapshot(snapshotId)
        publishInspectorSnapshot()
        return res
    }

    fun recordBackgroundSyncNote(note: String) {
        lastBackgroundSyncNote = note
        publishInspectorSnapshot()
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
            performanceMetrics = performanceTracker?.metrics?.value ?: AgentPerformanceMetrics(),
            learnedSkillsCount = selfEvolutionEngine?.getLearnedSkillsCount() ?: skillRegistry.catalog.value.count { it.isEvolved },
            evolutionHistory = selfEvolutionEngine?.evolutionHistory?.value.orEmpty(),
            lastEvolutionSummary = selfEvolutionEngine?.lastCycleSummary?.value.orEmpty(),
            lastBackgroundSyncNote = lastBackgroundSyncNote,
        )
    }
}
