package top.wkbin.taixu.harness.session

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

internal object SessionLaneLocks {
    private class LaneLock(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val laneLocks = ConcurrentHashMap<String, LaneLock>()
    suspend fun <T> withRetainedLaneLock(sessionId: String, laneName: String, block: suspend () -> T): T {
        val key = "$sessionId/$laneName"
        val holder = laneLocks.compute(key) { _, current ->
            (current ?: LaneLock()).also { it.users++ }
        }!!
        try {
            return holder.mutex.withLock { block() }
        } finally {
            // Count waiters as users. Remove only after the last holder leaves, so a new
            // caller cannot obtain a different mutex while an older waiter is still queued.
            laneLocks.compute(key) { _, current ->
                if (current !== holder) current else holder.takeIf { --it.users > 0 }
            }
        }
    }
}
