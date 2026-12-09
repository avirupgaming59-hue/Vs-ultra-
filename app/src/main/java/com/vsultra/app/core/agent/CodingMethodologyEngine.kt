package com.vsultra.app.core.agent

import com.vsultra.app.domain.PlanChecklistStatus
import com.vsultra.app.domain.PlanTaskItem
import com.vsultra.app.domain.TaskPlan
import com.vsultra.app.domain.WorkflowApproach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages live Antigravity / Claude Code structured checklists (`[ ]`, `[/]`, `[x]`)
 * exposed to both the agent loop and UI Activity/Inspector Drawer.
 */
class TaskPlanManager {
    private val _activePlan = MutableStateFlow<TaskPlan?>(null)
    val activePlan: StateFlow<TaskPlan?> = _activePlan.asStateFlow()

    fun createPlan(
        goalSummary: String,
        approach: WorkflowApproach,
        specSummary: String,
        stepTitles: List<String>,
    ): TaskPlan {
        val items = stepTitles.mapIndexed { idx, title ->
            PlanTaskItem(
                id = "step_${idx + 1}",
                title = title,
                status = if (idx == 0) PlanChecklistStatus.IN_PROGRESS else PlanChecklistStatus.PENDING,
            )
        }
        val plan = TaskPlan(
            planId = "plan_${System.currentTimeMillis()}",
            goalSummary = goalSummary.take(140),
            workflowApproach = approach,
            specSummary = specSummary,
            items = items,
        )
        _activePlan.value = plan
        return plan
    }

    fun updateStep(stepIdOrIndex: String, status: PlanChecklistStatus, detail: String = ""): TaskPlan? {
        val current = _activePlan.value ?: return null
        val targetIdx = stepIdOrIndex.toIntOrNull()?.minus(1)
        val updated = current.items.mapIndexed { idx, item ->
            val match = item.id == stepIdOrIndex || idx == targetIdx || item.title.equals(stepIdOrIndex, ignoreCase = true)
            if (match) item.copy(status = status, detail = detail.ifBlank { item.detail }) else item
        }
        val next = current.copy(items = updated, updatedAt = System.currentTimeMillis())
        _activePlan.value = next
        return next
    }

    fun markAllCompleted(note: String = "Verified"): TaskPlan? {
        val current = _activePlan.value ?: return null
        val updated = current.items.map { item ->
            if (item.status == PlanChecklistStatus.PENDING || item.status == PlanChecklistStatus.IN_PROGRESS) {
                item.copy(status = PlanChecklistStatus.DONE, detail = item.detail.ifBlank { note })
            } else item
        }
        val next = current.copy(items = updated, updatedAt = System.currentTimeMillis())
        _activePlan.value = next
        return next
    }

    fun formatChecklistMarkdown(): String {
        val p = _activePlan.value ?: return "No active TaskPlan."
        return buildString {
            appendLine("**TaskPlan (${p.workflowApproach.label}):** ${p.goalSummary}")
            if (p.specSummary.isNotBlank()) appendLine("_Spec:_ ${p.specSummary}")
            p.items.forEachIndexed { idx, item ->
                val detail = if (item.detail.isNotBlank()) " — ${item.detail}" else ""
                appendLine("${idx + 1}. ${item.status.marker} ${item.title}$detail")
            }
        }.trimEnd()
    }
}

/**
 * Adaptive Coding Methodology (`obra/superpowers` + `bmad-code-org/bmad-method`):
 * - Small fixes -> direct `read_file_range -> apply_exact_patch -> verify`.
 * - Multi-step features / builds -> `Brainstorm/Spec -> Git Checkpoint -> Bite-sized Plan -> TDD -> Independent Review`.
 */
object CodingMethodologyEngine {
    fun selectWorkflow(prompt: String): WorkflowApproach {
        val lower = prompt.lowercase()
        val isMultiStepFeature = prompt.length > 120 ||
            listOf(
                "build ", "create ", "implement ", "architect", "upgrade", "refactor", "fullstack",
                "feature", "doctor", "fix gradle", "add ", "design",
            ).any { lower.contains(it) } &&
            !listOf("typo", "rename one", "single line").any { lower.contains(it) }

        return if (isMultiStepFeature) WorkflowApproach.FULL_METHODOLOGY else WorkflowApproach.DIRECT_PATCH
    }

    fun buildWorkflowInstructions(approach: WorkflowApproach): String = when (approach) {
        WorkflowApproach.DIRECT_PATCH -> """
            ### Execution Methodology: Direct Precision Fix
            1. Locate target with `glob_files` / `grep_search`.
            2. Inspect exact lines with `read_file_range`.
            3. Apply minimal search/replace edit with `apply_exact_patch` (unique anchor).
            4. Verify cleanly (`run_tests`, `android_build_doctor`, or `browser_use` localhost check).
        """.trimIndent()

        WorkflowApproach.FULL_METHODOLOGY -> """
            ### Execution Methodology: Superpowers + BMad Autonomous Pipeline
            1. **Brainstorm / Brief Spec**: Identify exact files, dependencies, and acceptance tests before editing (`task_plan`).
            2. **Git / Snapshot Checkpoint**: Preserve clean rollback (`create_checkpoint` / `git_ops` if repo present).
            3. **TDD First**: Write or locate failing test / reproduction (`run_tests` or `android_build_doctor`).
            4. **Minimal Modular Implementation**: Inspect via `read_file_range`, patch via `apply_exact_patch`.
            5. **Strict Grounding & Independent Review**: Re-verify build/tests/localhost DOM (`browser_use`) with exit code 0 before reporting done.
        """.trimIndent()
    }
}
