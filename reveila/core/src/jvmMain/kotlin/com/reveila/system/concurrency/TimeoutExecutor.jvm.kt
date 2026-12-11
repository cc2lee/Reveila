package com.reveila.system.concurrency

import com.reveila.error.ExecutionTimeoutException
import com.reveila.safety.TraceContextHolder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

actual object TimeoutExecutor {
    private val threadSeq = AtomicInteger(1)
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "reveila-timeout-guard-${threadSeq.getAndIncrement()}").apply {
            isDaemon = true
        }
    }

    @Throws(ExecutionTimeoutException::class)
    actual fun <T> executeWithTimeout(
        timeoutMs: Long,
        operationName: String,
        block: () -> T
    ): T {
        if (timeoutMs <= 0L) {
            throw ExecutionTimeoutException(
                operationName = operationName,
                timeoutMs = 0L,
                message = "$operationName exceeded its time budget."
            )
        }
        val callerTrace = TraceContextHolder.getContext()
        val future = executor.submit(Callable {
            if (callerTrace != null) {
                TraceContextHolder.setContext(callerTrace)
            } else {
                TraceContextHolder.clear()
            }
            try {
                block()
            } finally {
                TraceContextHolder.clear()
            }
        })
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            val secs = ((timeoutMs + 999L) / 1000L).coerceAtLeast(1L)
            throw ExecutionTimeoutException(
                operationName = operationName,
                timeoutMs = timeoutMs,
                message = "$operationName timed out after ${secs}s. The remote server or cluster node may be unreachable.",
                cause = e
            )
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw ExecutionTimeoutException(
                operationName = operationName,
                timeoutMs = timeoutMs,
                message = "$operationName was interrupted.",
                cause = e
            )
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            throw cause
        }
    }
}
