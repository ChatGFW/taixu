package top.wkbin.taixu.runtime.diagnostics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemImeEvidenceTest {
    private val capturedAt = 1_790_000_020_000L
    private val validLine =
        "1790000019.100 42 42 I ImeTracker: ${SystemImeEvidence.DEFAULT_APP_PACKAGE}:abc: " +
            "onRequestShow at ORIGIN_CLIENT reason SHOW_SOFT_INPUT fromUser true\n"

    private open class FakeProcess(
        data: String,
        private val status: Int = 0,
    ) : Process() {
        var killed = false
        private val input = ByteArrayInputStream(data.toByteArray())
        override fun getInputStream(): InputStream = input
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun waitFor() = status
        override fun waitFor(timeout: Long, unit: TimeUnit) = true
        override fun exitValue() = status
        override fun destroy() { killed = true }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }

    @Test
    fun `parse authenticates pid, anchors shapes, and enforces window bounds`() {
        val tracker = SystemImeEvidence.parse(validLine.trimEnd(), 42, capturedAt)
        assertNotNull(tracker)
        assertEquals("requestShow", tracker!!.event)
        assertEquals(true, tracker.fromUser)
        assertEquals("SHOW_SOFT_INPUT", tracker.reason)
        assertEquals("imeTracker", tracker.origin)
        assertTrue(SystemImeEvidence.valid(tracker, capturedAt))

        // Spoofed PID rejected
        assertNull(SystemImeEvidence.parse(validLine.trimEnd(), 99, capturedAt))

        // Stale window rejected
        val stale = validLine.replace("1790000019.100", "1789999000.000").trimEnd()
        assertNull(SystemImeEvidence.parse(stale, 42, capturedAt))

        // InputMethodManager & RemoteInputConnectionImpl anchored patterns
        val imm = SystemImeEvidence.parse(
            "1790000019.200 42 42 D InputMethodManager: showSoftInput() view=EditText flags=0",
            42,
            capturedAt,
        )
        assertEquals("requestShow", imm?.event)
        assertEquals("inputMethodManager", imm?.origin)
        assertNull(imm?.fromUser)

        val closed = SystemImeEvidence.parse(
            "1790000019.300 42 42 W RemoteInputConnectionImpl: Calling View.onInputConnectionClosed()",
            42,
            capturedAt,
        )
        assertEquals("connectionClosed", closed?.event)
        assertEquals("inputConnection", closed?.origin)

        assertTrue(SystemImeEvidence.requestFresh(capturedAt - 1000L, capturedAt))
        assertFalse(SystemImeEvidence.requestFresh(capturedAt - 5000L, capturedAt))
    }

    @Test
    fun `consent is single-shot and cancelable`() {
        val consent = SystemImeConsent()
        assertFalse(consent.allowed())
        assertTrue(consent.approveAndConsume())
        assertTrue(consent.allowed())
        assertTrue(consent.consume())
        assertFalse(consent.allowed())

        assertTrue(consent.approveAndConsume())
        consent.cancel()
        assertFalse(consent.allowed())
        assertFalse(consent.consume())
    }

    @Test
    fun `logcat reader strips private lines, enforces bounds, and handles timeout`() {
        val normal = FakeProcess("private chat input\n$validLine")
        val ok = SystemImeLogcat.read(normal, 42, capturedAt)
        assertEquals("ok", ok.code)
        assertEquals(1, ok.events.size)
        assertFalse(ok.toString().contains("private chat"))
        assertTrue(normal.killed)

        for (payload in listOf(validLine.repeat(65), "x".repeat(SystemImeEvidence.MAX_BYTES + 1))) {
            val limited = FakeProcess(payload)
            val result = SystemImeLogcat.read(limited, 42, capturedAt)
            assertEquals("limitExceeded", result.code)
            assertTrue(result.events.isEmpty())
            assertTrue(limited.killed)
        }

        val oversized = FakeProcess(validLine.trimEnd() + "x".repeat(2100) + "\n" + validLine.trimEnd())
        assertEquals("noEvents", SystemImeLogcat.read(oversized, 42, capturedAt).code)

        assertEquals("unavailable", SystemImeLogcat.read(FakeProcess("denied", 1), 42, capturedAt).code)

        val stop = CountDownLatch(1)
        val blocked = object : FakeProcess("") {
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    stop.await(5, TimeUnit.SECONDS)
                    return -1
                }
            }

            override fun destroy() {
                super.destroy()
                stop.countDown()
            }
        }
        val timedOut = SystemImeLogcat.read(blocked, 42, capturedAt)
        assertEquals("timeout", timedOut.code)
        assertTrue(blocked.killed)
        assertTrue(timedOut.events.isEmpty())
    }
}
