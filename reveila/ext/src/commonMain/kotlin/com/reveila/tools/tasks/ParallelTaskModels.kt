package com.reveila.tools.tasks

/**
 * Specification for a single sub-task within a parallel processing batch.
 */
data class ParallelSubtaskSpec(
    val title: String,
    val prompt: String,
    val intent: String = "auto",
    val executionTarget: String = "auto",
    val requiresApproval: Boolean = false,
    val executionMode: String = "",
    val steps: List<Map<String, Any?>> = emptyList()
)

/**
 * Live execution state of an individual sub-task inside a [ParallelBatchRecord].
 */
data class ParallelSubtaskState(
    val taskId: String,
    val title: String,
    val prompt: String,
    var status: String = STATUS_PENDING,
    var result: String = "",
    var error: String = "",
    var toolAttachment: Map<String, Any?>? = null,
    val startedAtMs: Long = 0L,
    var completedAtMs: Long = 0L
) {
    fun isTerminal(): Boolean = status in TERMINAL_STATUSES

    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "taskId" to taskId,
        "title" to title,
        "prompt" to prompt,
        "status" to status,
        "result" to result,
        "error" to error,
        "startedAtMs" to startedAtMs,
        "completedAtMs" to completedAtMs
    ).apply {
        if (toolAttachment != null) {
            this["toolAttachment"] = toolAttachment
        }
    }

    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_WAITING_APPROVAL = "WAITING_APPROVAL"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_KILLED = "KILLED"

        val TERMINAL_STATUSES = setOf(STATUS_COMPLETED, STATUS_FAILED, STATUS_KILLED)
    }
}

/**
 * Persistent coordinator record for a parallel fan-out / fan-in batch of Reveila tasks.
 */
data class ParallelBatchRecord(
    val batchId: String,
    val goal: String,
    val aggregationPrompt: String = "",
    var status: String = STATUS_RUNNING,
    val subtasks: MutableList<ParallelSubtaskState> = mutableListOf(),
    var aggregatedResult: String = "",
    val createdAtMs: Long = 0L,
    var completedAtMs: Long = 0L,
    val actorId: String = "",
    val tenantId: String = "",
    val userId: String = "",
    val replyChannel: String = "",
    val replyTarget: String = "",
    val traceId: String = "",
    val preferredProvider: String = "",
    val spaceId: String = "main-space"
) {
    fun completedCount(): Int = subtasks.count { it.status == ParallelSubtaskState.STATUS_COMPLETED }
    fun failedCount(): Int = subtasks.count { it.status == ParallelSubtaskState.STATUS_FAILED }
    fun killedCount(): Int = subtasks.count { it.status == ParallelSubtaskState.STATUS_KILLED }
    fun waitingApprovalCount(): Int = subtasks.count { it.status == ParallelSubtaskState.STATUS_WAITING_APPROVAL }
    fun runningCount(): Int = subtasks.count {
        it.status == ParallelSubtaskState.STATUS_RUNNING || it.status == ParallelSubtaskState.STATUS_PENDING
    }

    fun allTerminal(): Boolean = subtasks.isNotEmpty() && subtasks.all { it.isTerminal() }

    fun toMap(includeFullResults: Boolean = true): Map<String, Any?> = linkedMapOf(
        "batchId" to batchId,
        "goal" to goal,
        "aggregationPrompt" to aggregationPrompt,
        "status" to status,
        "taskCount" to subtasks.size,
        "completedCount" to completedCount(),
        "failedCount" to failedCount(),
        "killedCount" to killedCount(),
        "waitingApprovalCount" to waitingApprovalCount(),
        "runningCount" to runningCount(),
        "createdAtMs" to createdAtMs,
        "completedAtMs" to completedAtMs,
        "actorId" to actorId,
        "tenantId" to tenantId,
        "userId" to userId,
        "replyChannel" to replyChannel,
        "replyTarget" to replyTarget,
        "traceId" to traceId,
        "aggregatedResult" to if (includeFullResults) aggregatedResult else aggregatedResult.take(400),
        "tasks" to subtasks.map { st ->
            if (includeFullResults) {
                st.toMap()
            } else {
                linkedMapOf(
                    "taskId" to st.taskId,
                    "title" to st.title,
                    "status" to st.status,
                    "resultPreview" to st.result.take(240),
                    "error" to st.error
                )
            }
        }
    )

    companion object {
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_AGGREGATING = "AGGREGATING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_PARTIAL_FAILURE = "PARTIAL_FAILURE"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_KILLED = "KILLED"
    }
}
