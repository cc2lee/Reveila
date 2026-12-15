package com.reveila.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalInferencePriorityGateTest {

    @BeforeTest
    fun setUp() {
        LocalInferencePriorityGate.resetForTesting()
    }

    @AfterTest
    fun tearDown() {
        LocalInferencePriorityGate.resetForTesting()
    }

    @Test
    fun `local background sandbox yields at step gate while interactive prompt is active and resumes immediately`() = runBlocking {
        val sandbox = TaskExecutionSandbox(
            sandboxId = "sb-local-1",
            taskId = "task-local-1",
            title = "Local Summary",
            session = AgentSession(sessionId = "sess-local-1", parentTraceId = "trace-local-1")
        )

        LocalInferencePriorityGate.beginInteractive()
        assertTrue(LocalInferencePriorityGate.hasInteractiveDemand())

        val passedGate = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            sandbox.checkExecutionGate(
                stepLabel = "Stage 3/3 • Executing on [On-Device Model]",
                yieldForInteractiveLocal = true
            )
            passedGate.complete(Unit)
        }

        // Wait until sandbox enters the yielded state
        withTimeout(2_000L) {
            while (!sandbox.currentStep.contains("Yielded to interactive chat", ignoreCase = true)) {
                delay(5)
            }
        }
        assertFalse(passedGate.isCompleted, "Local background task must stay yielded during interactive prompt")

        // Release interactive demand -> sandbox resumes immediately
        LocalInferencePriorityGate.endInteractive()
        assertFalse(LocalInferencePriorityGate.hasInteractiveDemand())

        withTimeout(2_000L) {
            passedGate.await()
            job.join()
        }
        assertEquals("Stage 3/3 • Executing on [On-Device Model]", sandbox.currentStep)
    }

    @Test
    fun `cloud background sandbox does not yield when local interactive demand is active`() = runBlocking {
        val sandbox = TaskExecutionSandbox(
            sandboxId = "sb-cloud-1",
            taskId = "task-cloud-1",
            title = "Cloud Research",
            session = AgentSession(sessionId = "sess-cloud-1", parentTraceId = "trace-cloud-1")
        )

        LocalInferencePriorityGate.beginInteractive()
        try {
            withTimeout(1_000L) {
                sandbox.checkExecutionGate(
                    stepLabel = "Stage 3/3 • Executing on Cloud LLM [DeepSeek]",
                    yieldForInteractiveLocal = false
                )
            }
            assertEquals("Stage 3/3 • Executing on Cloud LLM [DeepSeek]", sandbox.currentStep)
        } finally {
            LocalInferencePriorityGate.endInteractive()
        }
    }

    @Test
    fun `killing a yielded background sandbox cancels cleanly`() = runBlocking {
        val sandbox = TaskExecutionSandbox(
            sandboxId = "sb-kill-1",
            taskId = "task-kill-1",
            title = "Killable Task",
            session = AgentSession(sessionId = "sess-kill-1", parentTraceId = "trace-kill-1")
        )

        LocalInferencePriorityGate.beginInteractive()
        try {
            val job = launch(Dispatchers.Default) {
                sandbox.checkExecutionGate(
                    stepLabel = "Stage 3/3",
                    yieldForInteractiveLocal = true
                )
            }
            sandbox.workerJob = job

            withTimeout(2_000L) {
                while (!sandbox.currentStep.contains("Yielded to interactive chat", ignoreCase = true)) {
                    delay(5)
                }
            }

            sandbox.killExecution()
            withTimeout(2_000L) { job.join() }
            assertTrue(job.isCancelled)
            assertTrue(sandbox.isKilled())
        } finally {
            LocalInferencePriorityGate.endInteractive()
        }
    }
}
