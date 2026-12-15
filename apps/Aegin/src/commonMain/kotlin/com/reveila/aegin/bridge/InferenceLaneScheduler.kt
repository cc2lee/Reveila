package com.reveila.aegin.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Snapshot of current lane occupancy for observability and testing.
 */
data class LaneSchedulerSnapshot(
    val localBusy: Boolean,
    val localInteractiveWaiters: Int,
    val localBackgroundWaiters: Int,
    val cloudAvailablePermits: Int
)

/**
 * Resource-aware inference scheduler shared by interactive chat turns and background tasks.
 *
 * - [InferenceLane.LOCAL_GGUF]: strict concurrency = 1 with priority ordering so interactive
 *   chat turns always preempt waiting background tasks on mid-core mobile devices (preventing
 *   KV-cache OOM, CPU thrashing, and thermal throttling).
 * - [InferenceLane.CLOUD_NETWORK]: bounded parallel semaphore (default 3) so slow network /
 *   cloud calls never block local inference or each other.
 */
class InferenceLaneScheduler(
    private val cloudConcurrency: Int = DEFAULT_CLOUD_CONCURRENCY
) {
    private val cloudSemaphore = Semaphore(permits = cloudConcurrency.coerceAtLeast(1))

    private val localLock = Mutex()
    private var localBusy = false
    private var nextSeq = 0L
    private val localWaiters = mutableListOf<LocalWaiter>()

    private class LocalWaiter(
        val priority: Int,
        val seq: Long,
        val deferred: CompletableDeferred<Unit>
    )

    suspend fun <T> withLane(
        lane: InferenceLane,
        priority: Int = PRIORITY_INTERACTIVE,
        block: suspend () -> T
    ): T = when (lane) {
        InferenceLane.CLOUD_NETWORK -> cloudSemaphore.withPermit { block() }
        InferenceLane.LOCAL_GGUF -> {
            acquireLocal(priority)
            try {
                block()
            } finally {
                releaseLocal()
            }
        }
    }

    /**
     * Returns true if an interactive prompt is currently waiting for the local GGUF lane.
     * Local background tasks can poll this between steps to yield to interactive chat.
     */
    suspend fun hasInteractiveWaiter(): Boolean = localLock.withLock {
        localWaiters.any { it.priority >= PRIORITY_INTERACTIVE }
    }

    suspend fun snapshot(): LaneSchedulerSnapshot = localLock.withLock {
        LaneSchedulerSnapshot(
            localBusy = localBusy,
            localInteractiveWaiters = localWaiters.count { it.priority >= PRIORITY_INTERACTIVE },
            localBackgroundWaiters = localWaiters.count { it.priority < PRIORITY_INTERACTIVE },
            cloudAvailablePermits = cloudSemaphore.availablePermits
        )
    }

    private suspend fun acquireLocal(priority: Int) {
        val waiter: LocalWaiter? = localLock.withLock {
            if (!localBusy) {
                localBusy = true
                null
            } else {
                val w = LocalWaiter(
                    priority = priority,
                    seq = nextSeq++,
                    deferred = CompletableDeferred()
                )
                localWaiters.add(w)
                w
            }
        }
        if (waiter == null) return

        try {
            waiter.deferred.await()
        } catch (ce: CancellationException) {
            val grantedBeforeCancel = localLock.withLock {
                val removed = localWaiters.remove(waiter)
                !removed && waiter.deferred.isCompleted && !waiter.deferred.isCancelled
            }
            if (grantedBeforeCancel) {
                releaseLocal()
            }
            throw ce
        }
    }

    private suspend fun releaseLocal() {
        localLock.withLock {
            while (localWaiters.isNotEmpty()) {
                // Pick highest priority first; break ties by FIFO sequence number.
                var bestIdx = 0
                for (i in 1 until localWaiters.size) {
                    val cand = localWaiters[i]
                    val best = localWaiters[bestIdx]
                    if (cand.priority > best.priority ||
                        (cand.priority == best.priority && cand.seq < best.seq)
                    ) {
                        bestIdx = i
                    }
                }
                val next = localWaiters.removeAt(bestIdx)
                if (next.deferred.complete(Unit)) {
                    // Ownership transferred directly to `next`; localBusy remains true.
                    return
                }
            }
            localBusy = false
        }
    }

    companion object {
        const val PRIORITY_INTERACTIVE = 100
        const val PRIORITY_BACKGROUND_TASK = 10
        const val DEFAULT_CLOUD_CONCURRENCY = 3

        val Default: InferenceLaneScheduler = InferenceLaneScheduler()
    }
}
