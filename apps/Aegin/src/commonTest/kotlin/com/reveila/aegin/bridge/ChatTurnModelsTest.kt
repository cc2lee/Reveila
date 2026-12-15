package com.reveila.aegin.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatTurnModelsTest {

    @Test
    fun `resolveLane routes local mode to LOCAL_GGUF and cloud to CLOUD_NETWORK`() {
        assertEquals(
            InferenceLane.LOCAL_GGUF,
            ChatTurnCoordinator.resolveLane(assistantMode = "On-Device Model", isLocalMode = true, isAutoMode = false)
        )
        assertEquals(
            InferenceLane.LOCAL_GGUF,
            ChatTurnCoordinator.resolveLane(assistantMode = "On-Device Model", isLocalMode = false, isAutoMode = true)
        )
        assertEquals(
            InferenceLane.CLOUD_NETWORK,
            ChatTurnCoordinator.resolveLane(assistantMode = "DeepSeek", isLocalMode = false, isAutoMode = false)
        )
        assertEquals(
            InferenceLane.CLOUD_NETWORK,
            ChatTurnCoordinator.resolveLane(assistantMode = "Auto", isLocalMode = false, isAutoMode = true)
        )
    }

    @Test
    fun `shouldOfferBackgroundPromotion triggers only for active inline turns past threshold`() {
        val activeTurn = ChatTurnState(
            turnId = "t1",
            spaceId = "main-space",
            userMsgId = "u1",
            agentMsgId = "a1",
            rawPrompt = "Research competitors",
            wirePrompt = "Research competitors",
            assistantMode = "On-Device Model",
            modeBadge = "On-Device",
            tier = ExecutionTier.INLINE_TURN,
            status = TurnStatus.STREAMING,
            startedAtMs = 1_000L
        )

        assertFalse(ChatTurnCoordinator.shouldOfferBackgroundPromotion(activeTurn, nowMs = 9_999L))
        assertTrue(ChatTurnCoordinator.shouldOfferBackgroundPromotion(activeTurn, nowMs = 11_000L))
        assertFalse(
            ChatTurnCoordinator.shouldOfferBackgroundPromotion(
                activeTurn.copy(status = TurnStatus.QUEUED),
                nowMs = 20_000L
            )
        )
        assertFalse(
            ChatTurnCoordinator.shouldOfferBackgroundPromotion(
                activeTurn.copy(status = TurnStatus.COMPLETED),
                nowMs = 20_000L
            )
        )
        assertFalse(
            ChatTurnCoordinator.shouldOfferBackgroundPromotion(
                activeTurn.copy(tier = ExecutionTier.BACKGROUND_TASK),
                nowMs = 20_000L
            )
        )
    }
}
