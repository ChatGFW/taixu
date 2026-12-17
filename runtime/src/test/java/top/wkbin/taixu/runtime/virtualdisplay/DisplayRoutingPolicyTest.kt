package top.wkbin.taixu.runtime.virtualdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayRoutingPolicyTest {
    @Test
    fun `auto stays on main display for launcher systemui self or same foreground app`() {
        val launcher = DisplayRoutingPolicy.decide(
            mode = DisplayTargetMode.AUTO,
            virtualScreenEnabled = true,
            targetPackage = "com.miui.home.launcher",
            foregroundPackage = "top.wkbin.taixu",
            selfPackage = "top.wkbin.taixu",
        )
        assertFalse(launcher.useVirtualDisplay)

        val systemUi = DisplayRoutingPolicy.decide(
            mode = DisplayTargetMode.AUTO,
            virtualScreenEnabled = true,
            targetPackage = "com.android.systemui",
            foregroundPackage = "top.wkbin.taixu",
            selfPackage = "top.wkbin.taixu",
        )
        assertFalse(systemUi.useVirtualDisplay)

        val sameForeground = DisplayRoutingPolicy.decide(
            mode = DisplayTargetMode.AUTO,
            virtualScreenEnabled = true,
            targetPackage = "com.tencent.mm",
            foregroundPackage = "com.tencent.mm",
            selfPackage = "top.wkbin.taixu",
        )
        assertFalse(sameForeground.useVirtualDisplay)

        val crossApp = DisplayRoutingPolicy.decide(
            mode = DisplayTargetMode.AUTO,
            virtualScreenEnabled = true,
            targetPackage = "com.eg.android.AlipayGphone",
            foregroundPackage = "top.wkbin.taixu",
            selfPackage = "top.wkbin.taixu",
        )
        assertTrue(crossApp.useVirtualDisplay)
    }

    @Test
    fun `explicit modes and disabled virtual display override auto`() {
        val blockedVirtual = DisplayRoutingPolicy.decide(
            DisplayTargetMode.VIRTUAL,
            virtualScreenEnabled = false,
            targetPackage = "com.tencent.mm",
            foregroundPackage = "top.wkbin.taixu",
        )
        assertTrue(blockedVirtual.useVirtualDisplay)
        assertTrue(blockedVirtual.blocked)
        assertEquals(DisplayTargetMode.AUTO, DisplayTargetMode.parse("default"))
        assertEquals(
            false,
            DisplayRoutingPolicy.decide(
                DisplayTargetMode.MAIN,
                virtualScreenEnabled = true,
                targetPackage = "com.tencent.mm",
                foregroundPackage = "top.wkbin.taixu",
            ).useVirtualDisplay,
        )
        assertTrue(
            DisplayRoutingPolicy.decide(
                DisplayTargetMode.VIRTUAL,
                virtualScreenEnabled = true,
                targetPackage = "com.android.systemui",
                foregroundPackage = "com.android.systemui",
            ).useVirtualDisplay,
        )
    }
}
