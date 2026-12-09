package com.vsultra.app.domain

import kotlinx.serialization.Serializable

enum class PlanChecklistStatus(val marker: String) {
    PENDING("[ ]"),
    IN_PROGRESS("[/]"),
    DONE("[x]"),
    SKIPPED("[!]"),
}

@Serializable
data class PlanTaskItem(
    val id: String,
    val title: String,
    val status: PlanChecklistStatus = PlanChecklistStatus.PENDING,
    val detail: String = "",
)

enum class WorkflowApproach(val label: String) {
    DIRECT_PATCH("Direct Patch -> Verify"),
    FULL_METHODOLOGY("Superpowers + BMad TDD & Review"),
}

@Serializable
data class TaskPlan(
    val planId: String,
    val goalSummary: String,
    val workflowApproach: WorkflowApproach = WorkflowApproach.DIRECT_PATCH,
    val specSummary: String = "",
    val items: List<PlanTaskItem> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class SkillMetadata(
    val id: String,
    val title: String,
    val description: String,
    val triggers: List<String> = emptyList(),
    val sourceUrl: String = "builtin://skills",
    val isCustomImported: Boolean = false,
    val isEvolved: Boolean = false,
    val isCoreProtected: Boolean = false,
    val isUserLocked: Boolean = false,
    val version: Int = 1,
)

@Serializable
data class CodingSkillDocument(
    val metadata: SkillMetadata,
    val markdownBody: String,
)

@Serializable
enum class EngineOrigin {
    ONLINE,
    OFFLINE,
}

@Serializable
data class TaskPerformanceRecord(
    val id: String,
    val taskId: String,
    val engineOrigin: EngineOrigin,
    val category: String,
    val promptSummary: String,
    val succeededFirstPass: Boolean,
    val retryCount: Int = 0,
    val rollbackCount: Int = 0,
    val errorSignature: String = "",
    val appliedSkillIds: List<String> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis(),
)

@Serializable
data class WeakSpotMetric(
    val key: String,
    val category: String,
    val failureCount: Int,
    val retryCount: Int,
    val lastErrorSummary: String,
    val lastSeenAt: Long = System.currentTimeMillis(),
)

@Serializable
data class AgentPerformanceMetrics(
    val totalTasks: Int = 0,
    val firstPassSuccessCount: Int = 0,
    val firstPassSuccessRatePct: Float = 100f,
    val totalSelfHealingRetries: Int = 0,
    val userCorrectionsOrRollbacks: Int = 0,
    val weakSpots: List<WeakSpotMetric> = emptyList(),
    val recentTasks: List<TaskPerformanceRecord> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
enum class VerificationStatus {
    UNVERIFIED,
    SCHEMA_VALIDATED,
    TESTS_PASSED,
    TESTS_FAILED,
}

@Serializable
data class ExternalKnowledgeProposal(
    val proposalId: String,
    val sourceUrl: String,
    val repository: String,
    val retrievalTimestampMs: Long = System.currentTimeMillis(),
    val provenance: String = "UNTRUSTED_EXTERNAL_REFERENCE",
    val topicTitle: String,
    val redactedRules: List<String>,
    val triggers: List<String>,
    val verificationCommand: String,
    val securityCritical: Boolean = false,
    val rejectedInjectionCount: Int = 0,
    val approvedByHuman: Boolean = false,
)

@Serializable
data class SkillEvolutionSnapshot(
    val id: String,
    val skillId: String,
    val skillTitle: String,
    val version: Int,
    val triggerReason: String,
    val sourceErrorSignature: String = "",
    val previousMarkdown: String = "",
    val newMarkdown: String,
    val diffSummary: String,
    val sanityCheckPassed: Boolean,
    val sanityCheckNotes: String,
    val appliedByEngine: String = "SHARED",
    val timestampMs: Long = System.currentTimeMillis(),
    val rolledBack: Boolean = false,
    val verificationStatus: VerificationStatus = VerificationStatus.UNVERIFIED,
    val testsExecuted: Boolean = false,
)

@Serializable
data class SelfUpgradeCycleResult(
    val generatedOrUpdatedCount: Int,
    val skippedOrBlockedCount: Int,
    val snapshotIds: List<String>,
    val summary: String,
)

enum class MemoryLayer(val label: String) {
    OBSERVATION("Session Capture (L1)"),
    USER_PROJECT("User & Project (L2)"),
    KNOWLEDGE_GRAPH("Code & Decision Graph (L3)"),
}

@Serializable
data class MemoryObservation(
    val id: String,
    val sessionId: String,
    val layer: MemoryLayer,
    val workspaceScope: String,
    val toolName: String,
    val summary: String,
    val tags: String = "",
    val filePath: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

@Serializable
data class KnowledgeGraphEdge(
    val id: String,
    val fromNode: String,
    val relation: String,
    val toNode: String,
    val rationale: String = "",
    val verifiedFix: String = "",
    val workspaceSlug: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BrowserSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
)

@Serializable
data class BrowserVerifySnapshot(
    val url: String,
    val title: String = "",
    val httpCode: Int = 0,
    val visibleTextPreview: String = "",
    val consoleErrors: List<String> = emptyList(),
    val runtimeOverlaysDetected: List<String> = emptyList(),
    val domReady: Boolean = false,
    val usedLiveWebView: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BuildDoctorReport(
    val jdkInfo: String = "",
    val androidSdkRoot: String = "",
    val cmdlineToolsPath: String = "",
    val gradleWrapperVersion: String = "",
    val agpVersion: String = "",
    val kotlinVersion: String = "",
    val cpuArch: String = "",
    val arm64Aapt2Status: String = "",
    val sdkLicensesStatus: String = "",
    val issues: List<String> = emptyList(),
    val autoFixesApplied: List<String> = emptyList(),
    val verificationOutput: String = "",
    val ready: Boolean = false,
    val checkedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class BackgroundProcessEntry(
    val processId: String,
    val command: String,
    val workspaceSlug: String,
    val isRunning: Boolean,
    val exitCode: Int? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val recentOutputTail: String = "",
)

data class AgentInspectorState(
    val activePlan: TaskPlan? = null,
    val loadedSkills: List<SkillMetadata> = emptyList(),
    val allAvailableSkillsCount: Int = 0,
    val memoryHits: List<MemoryObservation> = emptyList(),
    val graphHits: List<KnowledgeGraphEdge> = emptyList(),
    val browserSnapshot: BrowserVerifySnapshot? = null,
    val buildDoctorReport: BuildDoctorReport? = null,
    val backgroundProcesses: List<BackgroundProcessEntry> = emptyList(),
    val reviewNotes: List<String> = emptyList(),
    val isPausedForApproval: Boolean = false,
    val performanceMetrics: AgentPerformanceMetrics = AgentPerformanceMetrics(),
    val learnedSkillsCount: Int = 0,
    val evolutionHistory: List<SkillEvolutionSnapshot> = emptyList(),
    val lastEvolutionSummary: String = "",
    val lastBackgroundSyncNote: String = "",
)
