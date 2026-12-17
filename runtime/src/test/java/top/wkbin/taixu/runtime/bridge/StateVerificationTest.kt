package top.wkbin.taixu.runtime.bridge

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StateVerificationTest {
    @Test
    fun `verify reports changed and verified when state transitions to expected`() {
        val report = StateVerification.verify(
            target = "settings.system.screen_brightness",
            before = "50",
            expected = "128",
            after = "128",
        )
        assertTrue(report.changed)
        assertTrue(report.verified)
        assertNull(report.errorCode)
        assertTrue(report.formatForAgent().contains("verified=true"))
    }

    @Test
    fun `verify treats unchanged already-target state as verified with changed=false`() {
        val report = StateVerification.verify(
            target = "settings.system.screen_brightness",
            before = "128",
            expected = "128",
            after = "128",
        )
        assertFalse(report.changed)
        assertTrue(report.verified)
    }

    @Test
    fun `verify reports STATE_CHANGE_UNCONFIRMED when silent rejection keeps old value`() {
        val report = StateVerification.verify(
            target = "settings.secure.accessibility_enabled",
            before = "0",
            expected = "1",
            after = "0",
        )
        assertFalse(report.changed)
        assertFalse(report.verified)
        assertEquals(ERROR_STATE_CHANGE_UNCONFIRMED, report.errorCode)
        val formatted = report.formatForAgent()
        assertTrue(formatted.startsWith("[$ERROR_STATE_CHANGE_UNCONFIRMED]"))
        assertTrue(formatted.contains("before=0"))
        assertTrue(formatted.contains("expected=1"))
        assertTrue(formatted.contains("after=0"))
    }

    @Test
    fun `pollReadback converges when readback stabilizes on second attempt`() = runBlocking {
        var reads = 0
        val report = StateVerification.pollReadback(
            target = "package.com.example.state",
            before = "enabled",
            expected = "disabled",
            attempts = 3,
            delayMs = 0L,
        ) {
            reads++
            if (reads == 1) "enabled" else "disabled"
        }
        assertEquals(2, reads)
        assertTrue(report.verified)
        assertTrue(report.changed)
    }

    @Test
    fun `verify preserves empty string so clearing a setting value confirms cleanly`() {
        val report = StateVerification.verify(
            target = "settings.global.captive_portal_http_url",
            before = "http://example.com",
            expected = "",
            after = "",
        )
        assertTrue(report.verified)
        assertTrue(report.changed)
        assertEquals("", report.after)
    }
}
