package com.reveila.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun `sandbox reports global safety pause instead of hanging silently at Initializing sandbox`() = runBlocking {
        val sandbox = TaskExecutionSandbox(
            sandboxId = "sb-global-pause-1",
            taskId = "task-global-pause-1",
            title = "Moon Distance",
            session = AgentSession(sessionId = "sess-global-pause-1", parentTraceId = "trace-gp-1")
        )
        val globallySuspended = AtomicBoolean(true)
        val passed = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            sandbox.checkExecutionGate(
                stepLabel = "Stage 1/3 • Preparing task...",
                isGlobalSuspended = { globallySuspended.get() }
            )
            passed.complete(Unit)
        }

        withTimeout(2_000L) {
            while (!sandbox.currentStep.contains("global safety pause", ignoreCase = true)) {
                delay(10)
            }
        }
        assertFalse(passed.isCompleted)

        globallySuspended.set(false)
        withTimeout(2_000L) {
            passed.await()
            job.join()
        }
        assertEquals("Stage 1/3 • Preparing task...", sandbox.currentStep)
    }

    @Test
    fun `LocalLlamaProvider lazily reloads native delegate after memory release`() {
        val prevDelegate = LocalLlamaProvider.nativeDelegate
        val prevLoader = LocalLlamaProvider.onDemandModelLoader
        val loaded = AtomicBoolean(false)
        val reloadCalls = AtomicInteger(0)

        val fakeDelegate = object : OnDeviceInferenceDelegate {
            override fun isModelLoaded(): Boolean = loaded.get()
            override fun getLoadedModelPath(): String = "/models/qwen2.5-1.5b-instruct-q4_k_m.gguf"
            override fun generateBlocking(formattedPrompt: String, stopToken: String, maxTokens: Int): String =
                "The Moon is about 384,400 km from Earth."
            override fun generateStream(formattedPrompt: String, stopToken: String, maxTokens: Int): Flow<String> =
                emptyFlow()
            override fun scheduleRelease() {
                loaded.set(false)
                LocalLlamaProvider.registerNativeDelegate(null)
            }
        }

        try {
            // Simulate released native delegate after app backgrounding / task kill
            LocalLlamaProvider.registerNativeDelegate(null)
            LocalLlamaProvider.onDemandModelLoader = {
                reloadCalls.incrementAndGet()
                loaded.set(true)
                LocalLlamaProvider.registerNativeDelegate(fakeDelegate)
                true
            }

            val provider = LocalLlamaProvider().apply {
                model = "qwen2.5-1.5b-instruct-q4_k_m.gguf"
            }
            val req = LlmRequest.builder()
                .messages(listOf(ReveilaMessage.user("how far is the Moon from the Earth")))
                .build()
            val resp = provider.invoke(req)

            assertEquals(1, reloadCalls.get(), "Expected onDemandModelLoader to reload the released model once")
            assertTrue(resp.content.orEmpty().contains("384,400 km"), "Expected response from reloaded native delegate: ${resp.content}")
        } finally {
            LocalLlamaProvider.registerNativeDelegate(prevDelegate)
            LocalLlamaProvider.onDemandModelLoader = prevLoader
        }
    }
}
