package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuiOwnNotificationAndCaptureTest {

    @Test
    fun `own notification mask protects own row only inside systemui shade`() {
        val shade = ScreenObservation(
            packageName = GuiOwnNotificationMask.SYSTEM_UI_PACKAGE,
            activityName = "NotificationShade",
            nodes = listOf(
                GuiNode(
                    id = 0, text = "", contentDesc = "",
                    resourceId = "com.android.systemui:id/expandableNotificationRow",
                    className = "android.widget.FrameLayout", packageName = "com.android.systemui",
                    clickable = true, scrollable = false, editable = false,
                    bounds = Rect(0, 100, 1080, 320),
                ),
                GuiNode(
                    id = 1, text = "太墟任务正在运行", contentDesc = "",
                    resourceId = "android:id/title",
                    className = "android.widget.TextView", packageName = "top.wkbin.taixu",
                    clickable = false, scrollable = false, editable = false,
                    bounds = Rect(40, 130, 600, 190),
                ),
                GuiNode(
                    id = 2, text = "", contentDesc = "",
                    resourceId = "com.android.systemui:id/expandableNotificationRow",
                    className = "android.widget.FrameLayout", packageName = "com.android.systemui",
                    clickable = true, scrollable = false, editable = false,
                    bounds = Rect(0, 340, 1080, 560),
                ),
                GuiNode(
                    id = 3, text = "微信新消息", contentDesc = "",
                    resourceId = "android:id/title",
                    className = "android.widget.TextView", packageName = "com.tencent.mm",
                    clickable = false, scrollable = false, editable = false,
                    bounds = Rect(40, 370, 500, 430),
                ),
            ),
        )

        val bounds = GuiOwnNotificationMask.ownNotificationBounds(shade, "top.wkbin.taixu")
        assertEquals(listOf(Rect(0, 100, 1080, 320)), bounds)
        assertTrue(GuiOwnNotificationMask.hitsOwnNotification(shade, "top.wkbin.taixu", 900, 200))
        assertFalse(GuiOwnNotificationMask.hitsOwnNotification(shade, "top.wkbin.taixu", 200, 400))
    }

    @Test
    fun `capture visibility reference count prevents premature restore across overlapping holds`() {
        val lock = GuiCaptureVisibility()
        assertFalse(lock.hidden)
        assertFalse(lock.releaseHide())

        assertTrue(lock.acquireHide())
        assertTrue(lock.hidden)
        assertEquals(1, lock.holdCount)

        // Second overlapping capture must not emit another transition and release must keep hidden
        assertFalse(lock.acquireHide())
        assertEquals(2, lock.holdCount)
        assertFalse(lock.releaseHide())
        assertTrue(lock.hidden)

        // Final release restores visibility
        assertTrue(lock.releaseHide())
        assertFalse(lock.hidden)
        assertEquals(0, lock.holdCount)
    }
}
