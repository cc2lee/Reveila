package com.reveila.system.concurrency

import com.reveila.error.ExecutionTimeoutException

/**
 * Multiplatform execution timeout guard at the Reveila core level.
 * Ensures blocking remote calls, AI Loop turns, tool invocations, and cluster RPCs
 * cannot hang indefinitely when connectivity drops or a remote host/process stalls.
 */
expect object TimeoutExecutor {
    @Throws(ExecutionTimeoutException::class)
    fun <T> executeWithTimeout(
        timeoutMs: Long,
        operationName: String,
        block: () -> T
    ): T
}
