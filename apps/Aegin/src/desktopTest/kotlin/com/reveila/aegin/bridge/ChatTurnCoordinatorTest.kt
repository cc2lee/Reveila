package com.reveila.aegin.bridge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChatTurnCoordinatorTest {

    private fun req(
        id: String,
        spaceId: String = "main-space",
        prompt: String = "prompt-$id",
        lane: InferenceLane = InferenceLane.LOCAL_GGUF
    ) = ChatTurnRequest(
        turnId = id,
        spaceId = spaceId,
        userMsgId = "u-$id",
        agentMsgId = "a-$id",
        rawPrompt = prompt,
        wirePrompt = prompt,
        assistantMode = if (lane == InferenceLane.LOCAL_GGUF) "On-Device Model" else "DeepSeek",
        modeBadge = if (lane == InferenceLane.LOCAL_GGUF) "On-Device" else "DeepSeek",
        lane = lane
    )

    @Test
    fun `local GGUF lane serializes execution and prioritizes interactive over background tasks`() = runBlocking {
        val scheduler = InferenceLaneScheduler(cloudConcurrency = 3)
        val firstAcquired = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val activeLocalCount = AtomicInteger(0)
        val maxConcurrentLocal = AtomicInteger(0)
        val order = mutableListOf<String>()

        val holder = launch(Dispatchers.Default) {
            scheduler.withLane(InferenceLane.LOCAL_GGUF, InferenceLaneScheduler.PRIORITY_BACKGROUND_TASK) {
                val cur = activeLocalCount.incrementAndGet()
                maxConcurrentLocal.accumulateAndGet(cur, ::maxOf)
                order.add("holder")
                firstAcquired.complete(Unit)
                releaseFirst.await()
                activeLocalCount.decrementAndGet()
            }
        }

        withTimeout(2_000L) { firstAcquired.await() }

        // Enqueue a background task FIRST, then an interactive chat prompt SECOND.
        val bgJob = launch(Dispatchers.Default) {
            scheduler.withLane(InferenceLane.LOCAL_GGUF, InferenceLaneScheduler.PRIORITY_BACKGROUND_TASK) {
                val cur = activeLocalCount.incrementAndGet()
                maxConcurrentLocal.accumulateAndGet(cur, ::maxOf)
                synchronized(order) { order.add("background-2") }
                activeLocalCount.decrementAndGet()
            }
        }
        // Give bgJob a moment to enter the waiter queue before interactive arrives
        while (scheduler.snapshot().localBackgroundWaiters < 1) {
            delay(5)
        }

        val interactiveJob = launch(Dispatchers.Default) {
            scheduler.withLane(InferenceLane.LOCAL_GGUF, InferenceLaneScheduler.PRIORITY_INTERACTIVE) {
                val cur = activeLocalCount.incrementAndGet()
                maxConcurrentLocal.accumulateAndGet(cur, ::maxOf)
                synchronized(order) { order.add("interactive-1") }
                activeLocalCount.decrementAndGet()
            }
        }
        while (!scheduler.hasInteractiveWaiter()) {
            delay(5)
        }

        assertTrue(scheduler.hasInteractiveWaiter())
        releaseFirst.complete(Unit)

        withTimeout(2_000L) {
            holder.join()
            interactiveJob.join()
            bgJob.join()
        }

        assertEquals(1, maxConcurrentLocal.get(), "LOCAL_GGUF must strictly serialize (concurrency = 1)")
        assertEquals(listOf("holder", "interactive-1", "background-2"), order)
    }

    @Test
    fun `cloud lane permits bounded parallel execution`() = runBlocking {
        val scheduler = InferenceLaneScheduler(cloudConcurrency = 3)
        val gate = CompletableDeferred<Unit>()
        val entered = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val jobs = (1..3).map {
            launch(Dispatchers.Default) {
                scheduler.withLane(InferenceLane.CLOUD_NETWORK) {
                    val cur = entered.incrementAndGet()
                    maxConcurrent.accumulateAndGet(cur, ::maxOf)
                    gate.await()
                }
            }
        }

        withTimeout(2_000L) {
            while (entered.get() < 3) delay(5)
        }
        gate.complete(Unit)
        jobs.forEach { it.join() }

        assertEquals(3, maxConcurrent.get(), "CLOUD_NETWORK should allow up to 3 concurrent requests")
    }

    @Test
    fun `same-space turns execute strictly FIFO and queued turn can be cancelled without stopping active turn`() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = ChatTurnCoordinator(
                scheduler = InferenceLaneScheduler(),
                scope = testScope
            )
            val t1Started = CompletableDeferred<Unit>()
            val releaseT1 = CompletableDeferred<Unit>()
            val t3Done = CompletableDeferred<ChatTurnState>()
            val executed = mutableListOf<String>()

            coordinator.enqueue(
                req("t1"),
                executor = TurnExecutor { _, _ ->
                    synchronized(executed) { executed.add("t1") }
                    t1Started.complete(Unit)
                    releaseT1.await()
                    TurnExecutionResult("reply-1")
                }
            )
            withTimeout(2_000L) { t1Started.await() }

            // Enqueue t2 and t3 while t1 is running
            coordinator.enqueue(
                req("t2"),
                executor = TurnExecutor { _, _ ->
                    synchronized(executed) { executed.add("t2") }
                    TurnExecutionResult("reply-2")
                }
            )
            coordinator.enqueue(
                req("t3"),
                executor = TurnExecutor { _, _ ->
                    synchronized(executed) { executed.add("t3") }
                    TurnExecutionResult("reply-3")
                },
                onTurnFinished = { t3Done.complete(it) }
            )

            // Wait for t2 & t3 to register in the queue
            withTimeout(2_000L) {
                while (coordinator.currentTurnsForSpace("main-space").count { it.status == TurnStatus.QUEUED } < 2) {
                    delay(5)
                }
            }

            // Cancel queued t2 before t1 finishes
            assertTrue(coordinator.cancelTurn("main-space", "t2"))

            // Release t1 -> t3 should run next, t2 never executes
            releaseT1.complete(Unit)
            val finalT3 = withTimeout(2_000L) { t3Done.await() }

            assertEquals(TurnStatus.COMPLETED, finalT3.status)
            assertEquals("reply-3", finalT3.streamedText)
            assertEquals(listOf("t1", "t3"), executed)
            val t2State = coordinator.currentTurnsForSpace("main-space").first { it.turnId == "t2" }
            assertEquals(TurnStatus.CANCELLED, t2State.status)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `promoting an active turn to background task immediately frees the queue for the next turn`() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = ChatTurnCoordinator(
                scheduler = InferenceLaneScheduler(),
                scope = testScope
            )
            val t1Started = CompletableDeferred<Unit>()
            val t2Done = CompletableDeferred<ChatTurnState>()

            coordinator.enqueue(
                req("t1", lane = InferenceLane.CLOUD_NETWORK),
                executor = TurnExecutor { _, _ ->
                    t1Started.complete(Unit)
                    delay(60_000L) // Long-running turn
                    TurnExecutionResult("never-reaches")
                }
            )
            withTimeout(2_000L) { t1Started.await() }

            coordinator.enqueue(
                req("t2", lane = InferenceLane.CLOUD_NETWORK),
                executor = TurnExecutor { _, _ -> TurnExecutionResult("fast-reply-2") },
                onTurnFinished = { t2Done.complete(it) }
            )

            val promoted = coordinator.promoteToBackgroundTask("main-space", "t1") { turn ->
                "task-${turn.turnId}"
            }
            assertNotNull(promoted)
            assertEquals(TurnStatus.PROMOTED_TO_TASK, promoted.status)
            assertEquals("task-t1", promoted.promotedTaskId)

            val finalT2 = withTimeout(2_000L) { t2Done.await() }
            assertEquals(TurnStatus.COMPLETED, finalT2.status)
            assertEquals("fast-reply-2", finalT2.streamedText)
        } finally {
            testScope.cancel()
        }
    }
}
