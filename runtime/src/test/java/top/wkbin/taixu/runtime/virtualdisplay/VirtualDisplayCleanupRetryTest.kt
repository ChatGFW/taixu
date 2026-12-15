package top.wkbin.taixu.runtime.virtualdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayCleanupRetryTest {

    @Test
    fun `retries failed cleanup until shutdown succeeds without replaying on other sessions`() {
        var shouldFail = true
        var attempts = 0
        val retry = VirtualDisplayCleanupRetry<String>(logger = null) {
            attempts++
            if (shouldFail) error("binder busy")
        }
        val ctrl = "stale-display-controller"

        retry.recordFailedCleanup("s1", ctrl)
        retry.recordFailedCleanup("s1", ctrl) // 去重不重复登记
        assertEquals(1, retry.pendingCount("s1"))
        assertTrue(retry.retryPending("s2")) // 无挂起会话直接放行

        assertFalse(retry.retryPending("s1"))
        assertEquals(1, attempts)
        assertEquals(1, retry.pendingCount("s1"))

        shouldFail = false
        assertTrue(retry.retryPending("s1"))
        assertEquals(2, attempts)
        assertEquals(0, retry.pendingCount("s1"))
        assertEquals(0, retry.pendingCount())
    }
}
