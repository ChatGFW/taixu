package top.wkbin.taixu.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiKeySchedulerNegativeClockTest {
    @Test
    fun `negative monotonic timestamps select fresh key, enforce cooldown, and recover cleanly`() {
        var nowMs = -50_000L
        val scheduler = ApiKeyScheduler(nowMillis = { nowMs })
        val keys = listOf("sk-alpha")

        val initial = scheduler.select(keys, rpmLimit = 0)
        assertEquals("sk-alpha", initial.key)

        scheduler.markRateLimited("sk-alpha", retryAfterSeconds = 5)
        nowMs = -47_000L // 3s later, still within 5s cooldown (-50_000 + 5_000 = -45_000)
        val blocked = scheduler.select(keys, rpmLimit = 0)
        assertNull(blocked.key)
        assertEquals(2_000L, blocked.waitMillis)

        nowMs = -45_000L
        val recovered = scheduler.select(keys, rpmLimit = 0)
        assertEquals("sk-alpha", recovered.key)
    }
}
