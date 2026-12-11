package com.reveila.system.concurrency

import com.reveila.error.ExecutionTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

actual object TimeoutExecutor {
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
        return try {
            runBlocking {
                withTimeout(timeoutMs) {
                    withContext(Dispatchers.Default) {
                        block()
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            val secs = ((timeoutMs + 999L) / 1000L).coerceAtLeast(1L)
            throw ExecutionTimeoutException(
                operationName = operationName,
                timeoutMs = timeoutMs,
                message = "$operationName timed out after ${secs}s. The remote server or cluster node may be unreachable.",
                cause = e
            )
        }
    }
}
