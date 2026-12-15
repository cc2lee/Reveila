package com.reveila.system

import com.reveila.system.concurrency.PlatformLock

/**
 * Pure Kotlin Multiplatform thread-safe performance tracker for distributed nodes.
 */
open class PerformanceTracker {

    companion object {
        const val DEFAULT_PENALTY_MS: Long = 5000L
        private val instance = PerformanceTracker()

        fun getInstance(): PerformanceTracker = instance
    }

    private val lock = PlatformLock()
    private var capacity: Int = 1000
    private val records: MutableList<Pair<Long, String>> = mutableListOf()

    open fun track(timeUsed: Long?, url: String?) {
        if (url == null || timeUsed == null) {
            return
        }
        lock.withLock {
            records.add(timeUsed to url)
            records.sortBy { it.first }
            while (records.size > capacity) {
                records.removeAt(records.lastIndex)
            }
        }
    }

    open fun size(): Int = lock.withLock { records.size }

    open fun getBestNodeUrl(): String? = lock.withLock {
        records.firstOrNull()?.second
    }

    open fun getCapacity(): Int = lock.withLock { capacity }

    open fun setCapacity(capacity: Int) {
        lock.withLock {
            this.capacity = capacity.coerceAtLeast(1)
            while (records.size > this.capacity) {
                records.removeAt(records.lastIndex)
            }
        }
    }

    open fun clear() {
        lock.withLock {
            records.clear()
        }
    }
}
