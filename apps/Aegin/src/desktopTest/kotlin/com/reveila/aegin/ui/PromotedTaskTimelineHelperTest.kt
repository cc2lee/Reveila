package com.reveila.aegin.ui

import com.reveila.aegin.bridge.TaskItem
import com.reveila.aegin.bridge.TurnStatus
import com.reveila.aegin.ui.screens.ChatMessage
import com.reveila.aegin.ui.screens.PROMOTED_TASK_STATUS_COMPLETED
import com.reveila.aegin.ui.screens.PROMOTED_TASK_STATUS_FAILED
import com.reveila.aegin.ui.screens.PROMOTED_TASK_STATUS_RUNNING
import com.reveila.aegin.ui.screens.PROMOTED_TASK_STATUS_WAITING_APPROVAL
import com.reveila.aegin.ui.screens.formatAdaptiveTaskResult
import com.reveila.aegin.ui.screens.mergeHydratedMessagesPreservingEphemeral
import com.reveila.aegin.ui.screens.reconcilePromotedTaskUpdate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PromotedTaskTimelineHelperTest {

    @Test
    fun mergePreservesAnchoredPromotedCardPositionWhenUserPromptPersisted() {
        val previous = listOf(
            ChatMessage(id = "u1", sender = "user", text = "who are you?", promotedTaskId = "task-1", promotedTaskPrompt = "who are you?"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task. You can continue chatting here while it runs.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-1",
                promotedTaskPrompt = "who are you?",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            ),
            ChatMessage(id = "u2", sender = "user", text = "what's in the news?"),
            ChatMessage(id = "a2", sender = "agent", text = "Here are today's headlines.")
        )
        val hydratedFromDb = listOf(
            ChatMessage(id = "db-u1", sender = "user", text = "who are you?"),
            ChatMessage(id = "db-u2", sender = "user", text = "what's in the news?"),
            ChatMessage(id = "db-a2", sender = "agent", text = "Here are today's headlines.")
        )

        val merged = mergeHydratedMessagesPreservingEphemeral(hydratedFromDb, previous)

        assertEquals(4, merged.size)
        assertEquals("who are you?", merged[0].text)
        assertEquals("a1", merged[1].id)
        assertEquals("what's in the news?", merged[2].text)
        assertEquals("Here are today's headlines.", merged[3].text)
    }

    @Test
    fun mergePreservesUnpersistedPromotedPairBeforeNewerTurns() {
        val previous = listOf(
            ChatMessage(id = "u1", sender = "user", text = "who are you?", promotedTaskId = "task-1", promotedTaskPrompt = "who are you?"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task. You can continue chatting here while it runs.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-1",
                promotedTaskPrompt = "who are you?",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            ),
            ChatMessage(id = "u2", sender = "user", text = "what's in the news?"),
            ChatMessage(id = "a2", sender = "agent", text = "Here are today's headlines.")
        )
        val hydratedFromDb = listOf(
            ChatMessage(id = "db-u2", sender = "user", text = "what's in the news?"),
            ChatMessage(id = "db-a2", sender = "agent", text = "Here are today's headlines.")
        )

        val merged = mergeHydratedMessagesPreservingEphemeral(hydratedFromDb, previous)

        assertEquals(4, merged.size)
        assertEquals("who are you?", merged[0].text)
        assertEquals("a1", merged[1].id)
        assertEquals("what's in the news?", merged[2].text)
        assertEquals("Here are today's headlines.", merged[3].text)
    }

    @Test
    fun reconcileShortResultWhenUserMovedOnUpdatesAnchorAndAppendsCompletionCard() {
        val messages = listOf(
            ChatMessage(id = "u1", sender = "user", text = "who are you?", promotedTaskId = "task-1"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task. You can continue chatting here while it runs.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-1",
                promotedTaskPrompt = "who are you?",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            ),
            ChatMessage(id = "u2", sender = "user", text = "what's in the news?"),
            ChatMessage(id = "a2", sender = "agent", text = "Top stories today...")
        )
        val task = TaskItem(
            taskId = "task-1",
            title = "who are you?",
            prompt = "who are you?",
            status = "COMPLETED",
            lastRunAt = 123456L,
            lastResult = "I am Aegin, your privacy-first AI assistant."
        )

        val result = reconcilePromotedTaskUpdate(messages, task)

        assertTrue(result.updated)
        assertTrue(result.appendedCompletionCard)
        assertEquals(PROMOTED_TASK_STATUS_COMPLETED, result.terminalStatus)
        assertEquals(5, result.messages.size)

        // Anchor remains at index 1 and is marked completed
        val anchor = result.messages[1]
        assertEquals("a1", anchor.id)
        assertEquals(PROMOTED_TASK_STATUS_COMPLETED, anchor.promotedTaskStatus)
        assertTrue(anchor.text.contains("result posted below"))

        // Completion card is appended at the bottom with attribution and full short result
        val card = result.messages.last()
        assertTrue(card.isBackgroundTaskResult)
        assertEquals("task-result-task-1", card.id)
        assertEquals("who are you?", card.promotedTaskPrompt)
        assertEquals("I am Aegin, your privacy-first AI assistant.", card.text)
        assertNull(card.fullTaskResultText)

        // Idempotent on repeat poll
        val repeat = reconcilePromotedTaskUpdate(result.messages, task)
        assertFalse(repeat.updated)
    }

    @Test
    fun reconcileLongResultProvidesPreviewAndFullText() {
        val longOutput = (1..12).joinToString("\n") { "Section $it: Detailed findings from the background analysis." }
        val (preview, full) = formatAdaptiveTaskResult(longOutput)

        assertNotNull(full)
        assertEquals(longOutput, full)
        assertTrue(preview.endsWith("…"))
        assertTrue(preview.length < longOutput.length)
    }

    @Test
    fun reconcileWhenUserDidNotMoveOnResolvesAnchorInPlaceWithoutDuplicateCard() {
        val messages = listOf(
            ChatMessage(id = "u1", sender = "user", text = "who are you?", promotedTaskId = "task-2"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task. You can continue chatting here while it runs.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-2",
                promotedTaskPrompt = "who are you?",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            )
        )
        val task = TaskItem(
            taskId = "task-2",
            title = "who are you?",
            prompt = "who are you?",
            status = "COMPLETED",
            lastRunAt = 123456L,
            lastResult = "I am Aegin."
        )

        val result = reconcilePromotedTaskUpdate(messages, task)

        assertTrue(result.updated)
        assertFalse(result.appendedCompletionCard)
        assertEquals(2, result.messages.size)
        assertEquals("I am Aegin.", result.messages[1].text)
        assertEquals(PROMOTED_TASK_STATUS_COMPLETED, result.messages[1].promotedTaskStatus)
    }

    @Test
    fun reconcileMapsAutonomousAgentExecutionErrorToFailedWithRetry() {
        val messages = listOf(
            ChatMessage(id = "u1", sender = "user", text = "who are you?", promotedTaskId = "task-3"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-3",
                promotedTaskPrompt = "who are you?",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            ),
            ChatMessage(id = "u2", sender = "user", text = "next question")
        )
        val failedTask = TaskItem(
            taskId = "task-3",
            title = "who are you?",
            prompt = "who are you?",
            status = "ACTIVE",
            currentStep = "Failed: Model timeout",
            lastRunAt = 999999L,
            lastResult = "Execution error: Model timeout"
        )

        val result = reconcilePromotedTaskUpdate(messages, failedTask)

        assertTrue(result.updated)
        assertEquals(PROMOTED_TASK_STATUS_FAILED, result.terminalStatus)
        val card = result.messages.last()
        assertTrue(card.isBackgroundTaskResult)
        assertTrue(card.isRetryableError)
        assertEquals("who are you?", card.retryPrompt)
    }

    @Test
    fun reconcileHandlesWaitingApprovalStatus() {
        val messages = listOf(
            ChatMessage(id = "u1", sender = "user", text = "deploy fix", promotedTaskId = "task-4"),
            ChatMessage(
                id = "a1",
                sender = "agent",
                text = "Moved to Background Task.",
                turnStatus = TurnStatus.PROMOTED_TO_TASK,
                promotedTaskId = "task-4",
                promotedTaskPrompt = "deploy fix",
                promotedTaskStatus = PROMOTED_TASK_STATUS_RUNNING
            ),
            ChatMessage(id = "u2", sender = "user", text = "status?")
        )
        val approvalTask = TaskItem(
            taskId = "task-4",
            title = "deploy fix",
            prompt = "deploy fix",
            status = "WAITING_APPROVAL",
            approvalReason = "Requires approval to modify repository files."
        )

        val result = reconcilePromotedTaskUpdate(messages, approvalTask)

        assertTrue(result.updated)
        assertEquals(PROMOTED_TASK_STATUS_WAITING_APPROVAL, result.terminalStatus)
        val card = result.messages.last()
        assertTrue(card.isBackgroundTaskResult)
        assertEquals("Requires approval to modify repository files.", card.text)
    }

    @Test
    fun formatAdaptiveTaskResultStripsTechnicalRoutingHeaders() {
        val raw = "[Selected LLM: LOCAL (On-Device Model) • Intent: LOCAL_TEXT_TRANSFORM]\n" +
            "Note: Task classified as LOCAL_TEXT_TRANSFORM. Configure a Cloud LLM with this intent in Studio -> Configuration for live cloud execution.\n" +
            "Here is the clean answer for the user."
        val (display, full) = formatAdaptiveTaskResult(raw)
        assertEquals("Here is the clean answer for the user.", display)
        assertEquals(null, full)
    }

    @Test
    fun mergePreservesLocalEmptyVaultNoticeMessagesAcrossDbHistorySync() {
        val hydratedFromDb = listOf(
            ChatMessage(id = "db-u1", sender = "user", text = "hello"),
            ChatMessage(id = "db-a1", sender = "agent", text = "Hi there!")
        )
        val previous = hydratedFromDb + listOf(
            ChatMessage(id = "local-notice-vault-user-1000", sender = "user", text = "Summarize my Knowledge Vault."),
            ChatMessage(id = "local-notice-vault-agent-1001", sender = "agent", text = "Your Knowledge Vault is currently empty.")
        )

        val merged = mergeHydratedMessagesPreservingEphemeral(hydratedFromDb, previous)

        assertEquals(4, merged.size)
        assertEquals("local-notice-vault-user-1000", merged[2].id)
        assertEquals("local-notice-vault-agent-1001", merged[3].id)
    }
}
