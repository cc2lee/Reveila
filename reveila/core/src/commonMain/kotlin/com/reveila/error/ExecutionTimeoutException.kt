package com.reveila.error

/**
 * Raised when a guarded operation (such as an AI Loop turn, remote LLM call,
 * tool execution, or Reveila Cluster RPC) exceeds its configured time budget.
 */
open class ExecutionTimeoutException(
    val operationName: String,
    val timeoutMs: Long,
    message: String = "$operationName timed out after ${timeoutMs / 1000}s.",
    cause: Throwable? = null
) : Exception(message, cause) {
    val isRetryable: Boolean = true
}
