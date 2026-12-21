package com.reveila.aegin.ui.screens

import com.reveila.aegin.bridge.ChatTurnState
import com.reveila.aegin.bridge.TurnStatus
import com.reveila.voice.HandsFreeHost
import com.reveila.voice.HandsFreeTurnSnapshot
import com.reveila.voice.HandsFreeTurnStatus

/**
 * Aegin's [HandsFreeHost]: forwards recognized prompts / cancellations from the shared
 * hands-free controller into HomeScreen's chat pipeline. Lambdas are (re)bound on each composition
 * so they always capture the latest HomeScreen state.
 */
internal class HomeHandsFreeBridge : HandsFreeHost {
    var submit: (String, (String) -> Unit) -> Unit = { _, _ -> }
    var cancel: (String?) -> Unit = {}

    override fun submitPrompt(prompt: String, onTurnEnqueued: (turnId: String) -> Unit) = submit(prompt, onTurnEnqueued)
    override fun cancelTurn(turnId: String?) = cancel(turnId)
}

internal fun ChatTurnState.toHandsFreeSnapshot(): HandsFreeTurnSnapshot = HandsFreeTurnSnapshot(
    turnId = turnId,
    status = when (status) {
        TurnStatus.QUEUED, TurnStatus.ROUTING -> HandsFreeTurnStatus.IN_PROGRESS
        TurnStatus.STREAMING -> HandsFreeTurnStatus.STREAMING
        TurnStatus.COMPLETED -> HandsFreeTurnStatus.COMPLETED
        TurnStatus.PROMOTED_TO_TASK -> HandsFreeTurnStatus.PROMOTED_TO_TASK
        TurnStatus.FAILED_RETRYABLE -> HandsFreeTurnStatus.FAILED_RETRYABLE
        TurnStatus.CANCELLED -> HandsFreeTurnStatus.CANCELLED
    },
    rawPrompt = rawPrompt,
    streamedText = streamedText,
    hasGovernancePrompt = governancePromptMessage != null,
    stageHint = when (status) {
        TurnStatus.QUEUED -> "Sending to Aegis…"
        TurnStatus.ROUTING -> "Routing request…"
        TurnStatus.STREAMING -> "Drafting reply…"
        else -> ""
    }
)
