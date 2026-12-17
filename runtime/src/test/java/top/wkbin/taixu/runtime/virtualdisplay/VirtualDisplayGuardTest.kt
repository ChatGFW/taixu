package top.wkbin.taixu.runtime.virtualdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayGuardTest {
    @Test
    fun `fails with DISPLAY_UNAVAILABLE instead of falling back to main display 0`() {
        val nullDisplay = VirtualDisplayGuard.requireLiveVirtualDisplay(null, serverReady = true, sessionId = "default")
        assertTrue(nullDisplay.isFailure)
        assertTrue(nullDisplay.exceptionOrNull()!!.message!!.contains(VirtualDisplayGuard.ERROR_DISPLAY_UNAVAILABLE))

        val mainDisplayId = VirtualDisplayGuard.requireLiveVirtualDisplay(0, serverReady = true, sessionId = "default")
        assertTrue(mainDisplayId.isFailure)
        assertTrue(mainDisplayId.exceptionOrNull()!!.message!!.contains(VirtualDisplayGuard.ERROR_DISPLAY_UNAVAILABLE))

        val deadServer = VirtualDisplayGuard.requireLiveVirtualDisplay(12, serverReady = false, sessionId = "default")
        assertTrue(deadServer.isFailure)
        assertTrue(deadServer.exceptionOrNull()!!.message!!.contains(VirtualDisplayGuard.ERROR_DISPLAY_UNAVAILABLE))

        val live = VirtualDisplayGuard.requireLiveVirtualDisplay(12, serverReady = true, sessionId = "default")
        assertTrue(live.isSuccess)
        assertEquals(12, live.getOrNull())
    }

    @Test
    fun `parseTaskIdForDisplay never grabs display 0 task via context compression`() {
        val dumpsys = """
            Display #0 (activities from top to bottom):
              * Task{abcd #101 type=standard A=10123:com.tencent.mm U=0 visible=true}
                mDisplayId=0
            Display #12 (activities from top to bottom):
              * Task{ef01 #202 type=standard A=10123:com.other.app U=0}
              * Task{2345 #203 type=standard A=10123:com.tencent.mm U=0}
        """.trimIndent()
        assertEquals(203, VirtualDisplayHandoff.parseTaskIdForDisplay(dumpsys, 12, "com.tencent.mm"))
        assertEquals(null, VirtualDisplayHandoff.parseTaskIdForDisplay(dumpsys, 99, "com.tencent.mm"))
    }
}
