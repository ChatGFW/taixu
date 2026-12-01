package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenObservationDifferTest {
    private fun sampleNodes(statusText: String = "关闭", extra: Int = 0): List<GuiNode> = listOf(
        node(0, "Wi-Fi", 0),
        node(1, "蓝牙", 100),
        node(2, statusText, 200),
        node(3, "移动网络", 300),
        node(4, "显示与亮度", 400 + extra),
        node(5, "声音与振动", 500),
    )

    private fun node(id: Int, text: String, top: Int) = GuiNode(
        id = id,
        text = text,
        contentDesc = "",
        resourceId = "com.android.settings:id/row_$id",
        className = "android.widget.TextView",
        packageName = "com.android.settings",
        clickable = true,
        scrollable = false,
        editable = false,
        bounds = Rect(0, top, 1080, top + 80),
    )

    @Test
    fun `emits delta when few nodes change and full tree on large change or turn reset`() {
        val differ = ScreenObservationDiffer()
        val firstObs = ScreenObservation("com.android.settings", "Main", sampleNodes())
        val first = differ.format(firstObs, turnEpoch = 0L)
        assertTrue(first.contains("【交互与可视节点】"))
        assertTrue(first.contains("[0] text=\"Wi-Fi\""))

        // 0 个节点变化 -> 返回一行提示，省略全部节点
        val same = differ.format(firstObs, turnEpoch = 0L)
        assertTrue(same.contains("完全一致"))
        assertFalse(same.contains("[0]"))

        // 1/6 (<= 1/3) 节点变化 -> 仅列出变化节点 [2]
        val slightChange = ScreenObservation("com.android.settings", "Main", sampleNodes(statusText = "已开启"))
        val delta = differ.format(slightChange, turnEpoch = 0L)
        assertTrue(delta.contains("【屏幕增量变化】"))
        assertTrue(delta.contains("[2] text=\"已开启\""))
        assertFalse(delta.contains("[0] text=\"Wi-Fi\""))

        // > 1/3 节点变化（同时改包名或大量节点） -> 回退完整树
        val switched = ScreenObservation("com.example.other", "Detail", sampleNodes())
        val fullAgain = differ.format(switched, turnEpoch = 0L)
        assertTrue(fullAgain.contains("【交互与可视节点】"))

        // turnEpoch 递增重置上下文 -> 即便同一画面也输出完整树
        val afterReset = differ.format(switched, turnEpoch = 1L)
        assertTrue(afterReset.contains("【交互与可视节点】"))
    }
}
