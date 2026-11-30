package com.reveila.tools.workflow

import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class WorkflowStep(
    val id: String,
    val title: String,
    val status: String = STATUS_PENDING, // PENDING | IN_PROGRESS | WAITING_FOR_USER | COMPLETED | FAILED | SKIPPED
    val notes: String = ""
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_IN_PROGRESS = "IN_PROGRESS"
        const val STATUS_WAITING_FOR_USER = "WAITING_FOR_USER"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_SKIPPED = "SKIPPED"
    }
}

@Serializable
data class WorkflowRun(
    val runId: String,
    val sessionId: String,
    val spaceId: String = "main-space",
    val goal: String,
    val status: String = STATUS_RUNNING, // RUNNING | WAITING_FOR_USER | COMPLETED | FAILED | CANCELLED
    val steps: List<WorkflowStep> = emptyList(),
    val currentStepIndex: Int = 0,
    val summary: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    companion object {
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_WAITING_FOR_USER = "WAITING_FOR_USER"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"
    }

    fun isActive(): Boolean = status == STATUS_RUNNING || status == STATUS_WAITING_FOR_USER

    fun formatForPrompt(): String {
        val sb = StringBuilder()
        sb.append("[ACTIVE MULTI-STEP WORKFLOW PLAN]\n")
        sb.append("Goal: ").append(goal).append("\n")
        sb.append("Status: ").append(status).append("\n")
        steps.forEachIndexed { idx, step ->
            val icon = when (step.status) {
                WorkflowStep.STATUS_COMPLETED -> "[DONE]"
                WorkflowStep.STATUS_IN_PROGRESS -> "[IN_PROGRESS]"
                WorkflowStep.STATUS_WAITING_FOR_USER -> "[WAITING_FOR_USER]"
                WorkflowStep.STATUS_FAILED -> "[FAILED]"
                WorkflowStep.STATUS_SKIPPED -> "[SKIPPED]"
                else -> "[PENDING]"
            }
            sb.append("${idx + 1}. $icon ${step.title}")
            if (step.notes.isNotBlank()) sb.append(" — ${step.notes}")
            sb.append("\n")
        }
        sb.append("Follow this checklist step by step. Update step statuses via `workflow_plan` as you progress, verify the final confirmation before calling `complete_plan`, and never skip verification.")
        return sb.toString()
    }
}

/**
 * Persists multi-step workflow plans per (spaceId, sessionId) so long-running interactive tasks
 * (e.g. applying for a job, multi-page forms, bookings) survive HITL credential/input pauses,
 * Live Browser takeovers, and app restarts.
 */
class WorkflowPlanStore(
    private val systemHome: String
) {
    private val fs = PlatformFileSystem()
    private val lock = PlatformLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val activeRunsBySession = mutableMapOf<String, WorkflowRun>()

    private fun workflowsDir(): String {
        val dir = fs.resolve(fs.resolve(systemHome, "data"), "workflows")
        try {
            if (!fs.exists(dir)) fs.createDirectories(dir)
        } catch (_: Exception) {
        }
        return dir
    }

    private fun sanitize(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

    private fun sessionKey(spaceId: String, sessionId: String): String =
        "${sanitize(spaceId)}__${sanitize(sessionId)}"

    private fun runFilePath(spaceId: String, sessionId: String): String =
        fs.resolve(workflowsDir(), "${sessionKey(spaceId, sessionId)}.json")

    fun createPlan(
        sessionId: String,
        spaceId: String,
        goal: String,
        stepTitles: List<String>
    ): WorkflowRun {
        val now = PlatformSystem.currentTimeMillis()
        val cleanSteps = stepTitles
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf("Analyze goal and gather required information", "Execute requested actions", "Verify completion and report result") }
            .mapIndexed { idx, title ->
                WorkflowStep(
                    id = "step-${idx + 1}",
                    title = title,
                    status = if (idx == 0) WorkflowStep.STATUS_IN_PROGRESS else WorkflowStep.STATUS_PENDING
                )
            }
        val run = WorkflowRun(
            runId = "wf-${Uuid.randomUuid().take(10)}",
            sessionId = sessionId,
            spaceId = spaceId,
            goal = goal.trim(),
            status = WorkflowRun.STATUS_RUNNING,
            steps = cleanSteps,
            currentStepIndex = 0,
            createdAtMs = now,
            updatedAtMs = now
        )
        saveRun(run)
        return run
    }

    fun getRun(spaceId: String, sessionId: String): WorkflowRun? {
        val key = sessionKey(spaceId, sessionId)
        val cached = lock.withLock { activeRunsBySession[key] }
        if (cached != null) return cached
        val path = runFilePath(spaceId, sessionId)
        if (!fs.exists(path)) return null
        return try {
            val loaded = json.decodeFromString<WorkflowRun>(fs.readText(path))
            lock.withLock { activeRunsBySession[key] = loaded }
            loaded
        } catch (_: Exception) {
            null
        }
    }

    fun getActiveRun(spaceId: String, sessionId: String): WorkflowRun? =
        getRun(spaceId, sessionId)?.takeIf { it.isActive() }

    fun updateStep(
        spaceId: String,
        sessionId: String,
        stepIndex: Int?,
        stepId: String?,
        newStatus: String,
        notes: String = ""
    ): WorkflowRun? {
        val existing = getRun(spaceId, sessionId) ?: return null
        val normStatus = normalizeStepStatus(newStatus)
        val targetIdx = when {
            !stepId.isNullOrBlank() -> existing.steps.indexOfFirst { it.id.equals(stepId.trim(), ignoreCase = true) }
            stepIndex != null && stepIndex >= 1 && (stepIndex - 1) in existing.steps.indices -> stepIndex - 1 // 1-based canonical numbering
            stepIndex != null && stepIndex == 0 && existing.steps.isNotEmpty() -> 0
            else -> existing.currentStepIndex.coerceIn(0, (existing.steps.size - 1).coerceAtLeast(0))
        }
        if (targetIdx !in existing.steps.indices) return existing

        val updatedSteps = existing.steps.toMutableList()
        val old = updatedSteps[targetIdx]
        updatedSteps[targetIdx] = old.copy(
            status = normStatus,
            notes = notes.ifBlank { old.notes }
        )

        // Ensure at most one step is IN_PROGRESS / WAITING_FOR_USER at a time
        if (normStatus == WorkflowStep.STATUS_IN_PROGRESS || normStatus == WorkflowStep.STATUS_WAITING_FOR_USER) {
            for (i in updatedSteps.indices) {
                if (i != targetIdx && (updatedSteps[i].status == WorkflowStep.STATUS_IN_PROGRESS || updatedSteps[i].status == WorkflowStep.STATUS_WAITING_FOR_USER)) {
                    updatedSteps[i] = updatedSteps[i].copy(status = WorkflowStep.STATUS_PENDING)
                }
            }
        }

        // Auto-advance the next pending step to IN_PROGRESS when the current step finishes
        var nextIndex = existing.currentStepIndex
        if (normStatus == WorkflowStep.STATUS_COMPLETED || normStatus == WorkflowStep.STATUS_SKIPPED) {
            val nextPending = updatedSteps.indexOfFirst { it.status == WorkflowStep.STATUS_PENDING }
            if (nextPending >= 0) {
                for (i in updatedSteps.indices) {
                    if (updatedSteps[i].status == WorkflowStep.STATUS_IN_PROGRESS) {
                        updatedSteps[i] = updatedSteps[i].copy(status = WorkflowStep.STATUS_PENDING)
                    }
                }
                updatedSteps[nextPending] = updatedSteps[nextPending].copy(status = WorkflowStep.STATUS_IN_PROGRESS)
                nextIndex = nextPending
            } else {
                nextIndex = targetIdx
            }
        } else if (normStatus == WorkflowStep.STATUS_IN_PROGRESS || normStatus == WorkflowStep.STATUS_WAITING_FOR_USER) {
            nextIndex = targetIdx
        }

        val runStatus = when {
            normStatus == WorkflowStep.STATUS_WAITING_FOR_USER -> WorkflowRun.STATUS_WAITING_FOR_USER
            updatedSteps.all { it.status == WorkflowStep.STATUS_COMPLETED || it.status == WorkflowStep.STATUS_SKIPPED } ->
                WorkflowRun.STATUS_COMPLETED
            else -> WorkflowRun.STATUS_RUNNING
        }

        val updated = existing.copy(
            status = runStatus,
            steps = updatedSteps,
            currentStepIndex = nextIndex,
            updatedAtMs = PlatformSystem.currentTimeMillis()
        )
        saveRun(updated)
        return updated
    }

    fun markWaitingForUser(spaceId: String, sessionId: String, reason: String = ""): WorkflowRun? {
        val existing = getActiveRun(spaceId, sessionId) ?: return null
        return updateStep(
            spaceId = spaceId,
            sessionId = sessionId,
            stepIndex = existing.currentStepIndex,
            stepId = null,
            newStatus = WorkflowStep.STATUS_WAITING_FOR_USER,
            notes = reason
        )
    }

    fun markResumed(spaceId: String, sessionId: String, note: String = ""): WorkflowRun? {
        val existing = getActiveRun(spaceId, sessionId) ?: return null
        return updateStep(
            spaceId = spaceId,
            sessionId = sessionId,
            stepIndex = existing.currentStepIndex,
            stepId = null,
            newStatus = WorkflowStep.STATUS_IN_PROGRESS,
            notes = note
        )
    }

    fun finishPlan(
        spaceId: String,
        sessionId: String,
        succeeded: Boolean,
        summary: String
    ): WorkflowRun? {
        val existing = getRun(spaceId, sessionId) ?: return null
        val finalSteps = existing.steps.map { step ->
            if (succeeded && (step.status == WorkflowStep.STATUS_IN_PROGRESS || step.status == WorkflowStep.STATUS_WAITING_FOR_USER)) {
                step.copy(status = WorkflowStep.STATUS_COMPLETED)
            } else if (!succeeded && step.status == WorkflowStep.STATUS_IN_PROGRESS) {
                step.copy(status = WorkflowStep.STATUS_FAILED, notes = summary.ifBlank { step.notes })
            } else {
                step
            }
        }
        val updated = existing.copy(
            status = if (succeeded) WorkflowRun.STATUS_COMPLETED else WorkflowRun.STATUS_FAILED,
            steps = finalSteps,
            summary = summary.trim(),
            updatedAtMs = PlatformSystem.currentTimeMillis()
        )
        saveRun(updated)
        return updated
    }

    fun clearPlan(spaceId: String, sessionId: String) {
        val key = sessionKey(spaceId, sessionId)
        lock.withLock { activeRunsBySession.remove(key) }
        val path = runFilePath(spaceId, sessionId)
        try {
            if (fs.exists(path)) fs.delete(path)
        } catch (_: Exception) {
        }
    }

    /**
     * Clears any unfinished RUNNING / WAITING_FOR_USER plans left on disk from a previous
     * process lifecycle (e.g., after an app restart or reinstall) whose in-memory tool
     * continuations no longer exist.
     */
    fun clearStaleActivePlans() {
        lock.withLock { activeRunsBySession.clear() }
        try {
            val dir = workflowsDir()
            if (!fs.exists(dir)) return
            fs.listRelativePaths(dir, ".json").forEach { relPath ->
                val filePath = fs.resolve(dir, relPath)
                try {
                    val run = json.decodeFromString<WorkflowRun>(fs.readText(filePath))
                    if (run.isActive()) {
                        fs.delete(filePath)
                    }
                } catch (_: Exception) {
                    try { fs.delete(filePath) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveRun(run: WorkflowRun) {
        val key = sessionKey(run.spaceId, run.sessionId)
        lock.withLock { activeRunsBySession[key] = run }
        try {
            fs.writeText(runFilePath(run.spaceId, run.sessionId), json.encodeToString(run))
        } catch (_: Exception) {
        }
    }

    private fun normalizeStepStatus(raw: String): String = when (raw.trim().uppercase()) {
        "DONE", "COMPLETE", "COMPLETED", "SUCCESS" -> WorkflowStep.STATUS_COMPLETED
        "IN_PROGRESS", "ACTIVE", "RUNNING", "STARTED" -> WorkflowStep.STATUS_IN_PROGRESS
        "WAITING", "WAITING_FOR_USER", "PAUSED", "BLOCKED" -> WorkflowStep.STATUS_WAITING_FOR_USER
        "FAILED", "ERROR" -> WorkflowStep.STATUS_FAILED
        "SKIPPED", "SKIP" -> WorkflowStep.STATUS_SKIPPED
        else -> WorkflowStep.STATUS_PENDING
    }
}
