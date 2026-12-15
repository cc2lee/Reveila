package com.reveila.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Shared KMP-safe priority gate that lets interactive local chat prompts preempt
 * multi-step local background tasks at cooperative step boundaries ([TaskExecutionSandbox.checkExecutionGate]).
 *
 * Uses a CAS-backed [MutableStateFlow] counter so:
 * - [beginInteractive] / [endInteractive] are non-blocking and safe from both sync and suspend callers.
 * - [awaitNoInteractiveDemand] suspends without polling and resumes immediately when the active
 *   interactive prompt finishes.
 */
object LocalInferencePriorityGate {
    private val _interactiveDemandCount = MutableStateFlow(0)
    val interactiveDemandCount: StateFlow<Int> = _interactiveDemandCount.asStateFlow()

    fun beginInteractive() {
        _interactiveDemandCount.update { it + 1 }
    }

    fun endInteractive() {
        _interactiveDemandCount.update { (it - 1).coerceAtLeast(0) }
    }

    fun hasInteractiveDemand(): Boolean = _interactiveDemandCount.value > 0

    inline fun <T> withInteractive(block: () -> T): T {
        beginInteractive()
        return try {
            block()
        } finally {
            endInteractive()
        }
    }

    /**
     * Suspends until no interactive local prompt is active or waiting.
     * Cooperates with coroutine cancellation (e.g., if a background task is killed while yielded).
     */
    suspend fun awaitNoInteractiveDemand() {
        if (_interactiveDemandCount.value > 0) {
            _interactiveDemandCount.first { it == 0 }
        }
    }

    /** Test helper to reset counter cleanly between isolated unit tests. */
    internal fun resetForTesting() {
        _interactiveDemandCount.value = 0
    }
}
