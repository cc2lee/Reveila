package com.reveila.system.concurrency

import com.reveila.error.ExecutionTimeoutException
import com.reveila.safety.TraceContextHolder
import com.reveila.safety.TraceContextSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TimeoutExecutorTest {

    @Test
    fun `executeWithTimeout returns value when operation finishes within budget`() {
        val result = TimeoutExecutor.executeWithTimeout(2_000L, "Fast Op") {
            "ok-42"
        }
        assertEquals("ok-42", result)
    }

    @Test
    fun `executeWithTimeout throws retryable ExecutionTimeoutException when operation hangs`() {
        val ex = assertFailsWith<ExecutionTimeoutException> {
            TimeoutExecutor.executeWithTimeout(120L, "Hung Remote Call") {
                Thread.sleep(5_000L)
                "never"
            }
        }
        assertTrue(ex.isRetryable)
        assertEquals("Hung Remote Call", ex.operationName)
        assertTrue(ex.message.orEmpty().contains("timed out", ignoreCase = true))
    }

    @Test
    fun `executeWithTimeout propagates TraceContextHolder into guarded block`() {
        TraceContextHolder.setContext(
            TraceContextSnapshot(traceId = "trace-timeout-test", spanId = "span-1", actorId = "user-1")
        )
        try {
            val observedTraceId = TimeoutExecutor.executeWithTimeout(2_000L, "Trace Op") {
                TraceContextHolder.getTraceId()
            }
            assertEquals("trace-timeout-test", observedTraceId)
        } finally {
            TraceContextHolder.clear()
        }
    }
}
