package com.reveila.aegin.ui.screens

import com.reveila.aegin.bridge.ChatToolAttachment
import com.reveila.aegin.bridge.TaskItem
import com.reveila.aegin.bridge.TurnStatus
import kotlinx.datetime.Clock

internal const val PROMOTED_TASK_STATUS_RUNNING = "RUNNING"
internal const val PROMOTED_TASK_STATUS_COMPLETED = "COMPLETED"
internal const val PROMOTED_TASK_STATUS_WAITING_APPROVAL = "WAITING_APPROVAL"
internal const val PROMOTED_TASK_STATUS_FAILED = "FAILED"
internal const val PROMOTED_TASK_STATUS_KILLED = "KILLED"

internal const val SHORT_TASK_RESULT_MAX_CHARS = 320
internal const val SHORT_TASK_RESULT_MAX_LINES = 5
internal const val PREVIEW_TASK_RESULT_MAX_CHARS = 240
internal const val PREVIEW_TASK_RESULT_MAX_LINES = 3

internal data class PromotedTaskReconcileResult(
    val messages: List<ChatMessage>,
    val updated: Boolean,
    val appendedCompletionCard: Boolean,
    val terminalStatus: String?
)

internal fun isPromotedTaskTerminalStatus(status: String?): Boolean {
    return when (status?.uppercase()) {
        PROMOTED_TASK_STATUS_COMPLETED,
        PROMOTED_TASK_STATUS_WAITING_APPROVAL,
        PROMOTED_TASK_STATUS_FAILED,
        PROMOTED_TASK_STATUS_KILLED -> true
        else -> false
    }
}

/**
 * Maps a [TaskItem] from `AutonomousAgent` to a normalized promoted-task lifecycle status.
 * Returns null if the task is still running / not yet reportable.
 */
internal fun resolveReportableTaskStatus(task: TaskItem): String? {
    val rawStatus = task.status.trim().uppercase()
    val cleanedResult = stripTechnicalTaskHeaders(task.lastResult)
    val looksLikeFailure = cleanedResult.startsWith("Execution error:", ignoreCase = true) ||
        cleanedResult.startsWith("⚠️") ||
        cleanedResult.contains("Request timed out", ignoreCase = true) ||
        cleanedResult.contains("timed out after", ignoreCase = true)
    return when {
        rawStatus == "WAITING_APPROVAL" -> PROMOTED_TASK_STATUS_WAITING_APPROVAL
        rawStatus == "KILLED" -> PROMOTED_TASK_STATUS_KILLED
        rawStatus == "FAILED" || rawStatus == "ERROR" -> PROMOTED_TASK_STATUS_FAILED
        rawStatus == "COMPLETED" && looksLikeFailure -> PROMOTED_TASK_STATUS_FAILED
        rawStatus == "COMPLETED" -> PROMOTED_TASK_STATUS_COMPLETED
        task.lastRunAt > 0L && (
            task.currentStep.startsWith("Failed:", ignoreCase = true) || looksLikeFailure
            ) -> PROMOTED_TASK_STATUS_FAILED
        else -> null
    }
}

private val TECHNICAL_TASK_HEADER_REGEX = Regex(
    "^\\[Selected LLM:[^\\]]*\\]\\s*\\r?\\n?",
    setOf(RegexOption.IGNORE_CASE)
)

private val TECHNICAL_ROUTING_NOTE_REGEX = Regex(
    "^Note:\\s*Task classified as\\s+[A-Z0-9_]+\\.[^\\r\\n]*\\r?\\n?",
    setOf(RegexOption.IGNORE_CASE)
)

/**
 * Strips internal LLM routing/intent diagnostic headers (e.g. `[Selected LLM: ... • Intent: ...]`)
 * so end-user background task report cards show only the actual answer.
 */
internal fun stripTechnicalTaskHeaders(rawResult: String): String {
    var text = rawResult.trim()
    text = text.replaceFirst(TECHNICAL_TASK_HEADER_REGEX, "").trimStart()
    text = text.replaceFirst(TECHNICAL_ROUTING_NOTE_REGEX, "").trimStart()
    return text.trim()
}

/**
 * Formats a background task result for progressive disclosure:
 * - Short results (<= 320 chars and <= 5 lines) are returned in full (`fullText = null`).
 * - Longer results return a 2-3 line preview in `displayText` plus the full output in `fullText`.
 */
internal fun formatAdaptiveTaskResult(rawResult: String): Pair<String, String?> {
    val cleaned = stripTechnicalTaskHeaders(rawResult)
    if (cleaned.isEmpty()) {
        return "Task finished with no text output." to null
    }
    val lines = cleaned.lines()
    if (cleaned.length <= SHORT_TASK_RESULT_MAX_CHARS && lines.size <= SHORT_TASK_RESULT_MAX_LINES) {
        return cleaned to null
    }
    val limitedLines = lines.take(PREVIEW_TASK_RESULT_MAX_LINES).joinToString("\n").trim()
    val preview = if (limitedLines.length > PREVIEW_TASK_RESULT_MAX_CHARS) {
        limitedLines.take(PREVIEW_TASK_RESULT_MAX_CHARS).trimEnd() + "…"
    } else if (lines.size > PREVIEW_TASK_RESULT_MAX_LINES || limitedLines.length < cleaned.length) {
        limitedLines.trimEnd() + "…"
    } else {
        limitedLines
    }
    return preview to cleaned
}

/**
 * Merges DB-hydrated messages with ephemeral UI-only messages (promoted task anchors,
 * completion cards, queued turns) while preserving their original chronological positions
 * instead of appending them to the end of the chat history.
 */
internal fun mergeHydratedMessagesPreservingEphemeral(
    hydrated: List<ChatMessage>,
    previous: List<ChatMessage>
): List<ChatMessage> {
    if (previous.isEmpty()) return hydrated
    if (hydrated.isEmpty()) return previous

    fun isEphemeral(m: ChatMessage): Boolean {
        return m.id.startsWith("local-notice-") ||
            m.promotedTaskId != null ||
            m.isBackgroundTaskResult ||
            m.turnStatus == TurnStatus.QUEUED ||
            m.turnStatus == TurnStatus.PROMOTED_TO_TASK
    }

    fun matchesMessage(a: ChatMessage, b: ChatMessage): Boolean {
        return a.id == b.id || (a.sender == b.sender && a.text.trim() == b.text.trim())
    }

    val merged = hydrated.toMutableList()
    var lastMatchedMergedIdx = -1

    for (prevIdx in previous.indices) {
        val msg = previous[prevIdx]
        val alreadyInHydratedIdx = merged.withIndex()
            .firstOrNull { (idx, candidate) -> idx > lastMatchedMergedIdx && matchesMessage(candidate, msg) }
            ?.index

        if (alreadyInHydratedIdx != null) {
            // Preserve promotedTaskId metadata on matched user messages if present.
            val existing = merged[alreadyInHydratedIdx]
            if (msg.promotedTaskId != null && existing.promotedTaskId == null) {
                merged[alreadyInHydratedIdx] = existing.copy(
                    turnId = msg.turnId ?: existing.turnId,
                    turnStatus = msg.turnStatus ?: existing.turnStatus,
                    promotedTaskId = msg.promotedTaskId,
                    promotedTaskPrompt = msg.promotedTaskPrompt ?: existing.promotedTaskPrompt
                )
            }
            lastMatchedMergedIdx = alreadyInHydratedIdx
            continue
        }

        if (!isEphemeral(msg)) {
            continue
        }

        // If this is an anchor card for a promoted task, prefer placing it right after the newest
        // matching user prompt (never an older duplicate at the top of chat history).
        var anchorIdx: Int? = null
        if (!msg.isBackgroundTaskResult && msg.sender == "agent" && !msg.promotedTaskPrompt.isNullOrBlank()) {
            val promptNorm = msg.promotedTaskPrompt.trim()
            val promptIdx = merged.indexOfLast { it.sender == "user" && it.text.trim() == promptNorm }
            if (promptIdx >= 0 && (lastMatchedMergedIdx < 0 || promptIdx >= lastMatchedMergedIdx)) {
                anchorIdx = promptIdx
            }
        }

        val insertIdx = when {
            anchorIdx != null -> (anchorIdx + 1).coerceIn(0, merged.size)
            lastMatchedMergedIdx >= 0 -> (lastMatchedMergedIdx + 1).coerceIn(0, merged.size)
            else -> {
                // No preceding message in `previous` matched `hydrated` yet.
                // If a later message in `previous` matches `hydrated`, insert right before that match
                // (preserving unpersisted ephemeral turns that preceded newer DB messages).
                val nextHydratedMatchIdx = ((prevIdx + 1) until previous.size)
                    .firstNotNullOfOrNull { futureIdx ->
                        val futureMsg = previous[futureIdx]
                        merged.indexOfFirst { matchesMessage(it, futureMsg) }.takeIf { it >= 0 }
                    }
                when {
                    nextHydratedMatchIdx != null -> nextHydratedMatchIdx
                    msg.timestampMs > 0L -> {
                        val afterOlder = merged.indexOfLast { it.timestampMs in 1L..msg.timestampMs }
                        if (afterOlder >= 0) afterOlder + 1 else merged.size
                    }
                    else -> merged.size
                }
            }
        }
        merged.add(insertIdx, msg)
        lastMatchedMergedIdx = insertIdx
    }

    return merged
}

/**
 * Reconciles a terminal/reportable [TaskItem] state into the chat timeline:
 * - If the user has NOT sent newer messages after the anchored card, resolves the anchored card in place.
 * - If the user HAS moved on to newer prompts, updates the anchored card in place to a compact resolved state
 *   and appends a clearly attributed completion notification card at the bottom of the chat.
 */
internal fun reconcilePromotedTaskUpdate(
    messages: List<ChatMessage>,
    task: TaskItem,
    toolAttachment: ChatToolAttachment? = null
): PromotedTaskReconcileResult {
    val reportableStatus = resolveReportableTaskStatus(task)
        ?: return PromotedTaskReconcileResult(messages, updated = false, appendedCompletionCard = false, terminalStatus = null)

    val anchorIdx = messages.indexOfFirst {
        it.sender == "agent" && !it.isBackgroundTaskResult && it.promotedTaskId == task.taskId
    }
    if (anchorIdx < 0) {
        return PromotedTaskReconcileResult(messages, updated = false, appendedCompletionCard = false, terminalStatus = reportableStatus)
    }

    val anchor = messages[anchorIdx]
    if (anchor.promotedTaskStatus == reportableStatus) {
        return PromotedTaskReconcileResult(messages, updated = false, appendedCompletionCard = false, terminalStatus = reportableStatus)
    }

    val promptText = anchor.promotedTaskPrompt?.takeIf { it.isNotBlank() }
        ?: task.prompt.takeIf { it.isNotBlank() }
        ?: task.title

    val completionCardId = "task-result-${task.taskId}"
    val existingCompletionIdx = messages.indexOfFirst { it.id == completionCardId }

    val hasNewerMessagesAfterAnchor = messages.indices.any { idx ->
        idx > anchorIdx && messages[idx].id != completionCardId
    }

    val rawResultText = when (reportableStatus) {
        PROMOTED_TASK_STATUS_COMPLETED -> task.lastResult.ifBlank { "Task completed." }
        PROMOTED_TASK_STATUS_WAITING_APPROVAL -> task.approvalReason.ifBlank {
            task.lastResult.ifBlank { "This background task requires your approval before continuing." }
        }
        PROMOTED_TASK_STATUS_FAILED -> task.lastResult.ifBlank {
            task.currentStep.ifBlank { "Background task failed." }
        }
        PROMOTED_TASK_STATUS_KILLED -> task.lastResult.ifBlank { "Background task was stopped." }
        else -> task.lastResult
    }

    val (displayResult, fullResult) = if (reportableStatus == PROMOTED_TASK_STATUS_COMPLETED) {
        formatAdaptiveTaskResult(rawResultText)
    } else {
        stripTechnicalTaskHeaders(rawResultText) to null
    }

    val statusBadge = when (reportableStatus) {
        PROMOTED_TASK_STATUS_COMPLETED -> "Background Task • Done"
        PROMOTED_TASK_STATUS_WAITING_APPROVAL -> "Action Needed"
        PROMOTED_TASK_STATUS_FAILED -> "Task Failed"
        PROMOTED_TASK_STATUS_KILLED -> "Task Stopped"
        else -> "Background Task"
    }

    val updatedList = messages.toMutableList()

    val finishedTs = task.lastRunAt.takeIf { it > 0L } ?: Clock.System.now().toEpochMilliseconds()
    val finishedLabel = formatChatTimestampLabel(finishedTs)

    if (!hasNewerMessagesAfterAnchor) {
        // User did not move on: resolve the anchored card cleanly in place.
        updatedList[anchorIdx] = anchor.copy(
            text = displayResult,
            modeBadge = statusBadge,
            timestampLabel = finishedLabel,
            timestampMs = finishedTs,
            toolAttachment = toolAttachment ?: anchor.toolAttachment,
            promotedTaskPrompt = promptText,
            promotedTaskStatus = reportableStatus,
            fullTaskResultText = fullResult,
            isRetryableError = reportableStatus == PROMOTED_TASK_STATUS_FAILED,
            retryPrompt = if (reportableStatus == PROMOTED_TASK_STATUS_FAILED) promptText else anchor.retryPrompt
        )
        return PromotedTaskReconcileResult(
            messages = updatedList,
            updated = true,
            appendedCompletionCard = false,
            terminalStatus = reportableStatus
        )
    }

    // User moved on to newer prompts: keep anchor compact in place and post attributed completion card at bottom.
    val anchorResolvedText = when (reportableStatus) {
        PROMOTED_TASK_STATUS_COMPLETED -> "Background task completed — result posted below."
        PROMOTED_TASK_STATUS_WAITING_APPROVAL -> "Background task is waiting for your approval — see below."
        PROMOTED_TASK_STATUS_FAILED -> "Background task failed — see details below."
        PROMOTED_TASK_STATUS_KILLED -> "Background task was stopped."
        else -> anchor.text
    }

    updatedList[anchorIdx] = anchor.copy(
        text = anchorResolvedText,
        modeBadge = statusBadge,
        promotedTaskPrompt = promptText,
        promotedTaskStatus = reportableStatus
    )

    val completionCard = ChatMessage(
        id = completionCardId,
        sender = "agent",
        text = displayResult,
        modeBadge = statusBadge,
        timestampLabel = finishedLabel,
        timestampMs = finishedTs,
        toolAttachment = toolAttachment,
        turnId = anchor.turnId,
        turnStatus = anchor.turnStatus,
        promotedTaskId = task.taskId,
        promotedTaskPrompt = promptText,
        promotedTaskStatus = reportableStatus,
        isBackgroundTaskResult = true,
        fullTaskResultText = fullResult,
        isRetryableError = reportableStatus == PROMOTED_TASK_STATUS_FAILED,
        retryPrompt = if (reportableStatus == PROMOTED_TASK_STATUS_FAILED) promptText else null
    )

    val appended: Boolean
    if (existingCompletionIdx >= 0) {
        updatedList[existingCompletionIdx] = completionCard
        appended = false
    } else {
        updatedList.add(completionCard)
        appended = true
    }

    return PromotedTaskReconcileResult(
        messages = updatedList,
        updated = true,
        appendedCompletionCard = appended,
        terminalStatus = reportableStatus
    )
}
