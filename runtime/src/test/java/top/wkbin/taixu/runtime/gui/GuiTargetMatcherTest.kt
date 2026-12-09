package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuiTargetMatcherTest {

    @Before
    fun setUp() {
        UiSettleSignal.resetForTest()
    }

    @After
    fun tearDown() {
        UiSettleSignal.resetForTest()
    }

    @Test
    fun `resolve returns matched with resolved coordinates on minor drift`() {
        val expected = GuiTargetMatcher.Identity(
            text = "发送",
            resourceId = "com.example.chat:id/send",
            className = "android.widget.Button",
            packageName = "com.example.chat",
            centerX = 900,
            centerY = 1800,
            width = 160,
            height = 80,
            clickable = true,
        )
        val shiftedNode = node(
            id = 1,
            text = "发送",
            resourceId = "com.example.chat:id/send",
            className = "android.widget.Button",
            packageName = "com.example.chat",
            clickable = true,
            bounds = Rect(820, 1720, 980, 1800), // center=(900, 1760), drift=40px
        )
        val obs = ScreenObservation(
            packageName = "com.example.chat",
            activityName = "ChatActivity",
            nodes = listOf(shiftedNode),
        )

        val result = GuiTargetMatcher.resolve(expected, obs, maxDriftPx = 120)
        assertTrue(result is GuiTargetMatcher.Result.Matched)
        val matched = result as GuiTargetMatcher.Result.Matched
        assertEquals(900, matched.resolvedX)
        assertEquals(1760, matched.resolvedY)
        assertTrue(matched.drifted)
    }

    @Test
    fun `resolve returns replaced when popup covers original coordinate`() {
        val expected = GuiTargetMatcher.Identity(
            text = "下一步",
            resourceId = "com.example.app:id/next_btn",
            className = "android.widget.Button",
            packageName = "com.example.app",
            centerX = 540,
            centerY = 1600,
            clickable = true,
        )
        val overlayButton = node(
            id = 2,
            text = "确认支付 199 元",
            resourceId = "com.example.app:id/dialog_ok",
            className = "android.widget.Button",
            packageName = "com.example.app",
            clickable = true,
            bounds = Rect(300, 1520, 780, 1680),
        )
        val obs = ScreenObservation(
            packageName = "com.example.app",
            activityName = "PayDialog",
            nodes = listOf(overlayButton),
        )

        val result = GuiTargetMatcher.resolve(expected, obs)
        assertTrue(result is GuiTargetMatcher.Result.Replaced)
        val replaced = result as GuiTargetMatcher.Result.Replaced
        assertEquals("target_replaced_at_point", replaced.reason)
        assertEquals("确认支付 199 元", replaced.currentLabel)
    }

    @Test
    fun `resolve rejects recycled resourceId when label completely changes`() {
        val expected = GuiTargetMatcher.Identity(
            text = "收藏",
            resourceId = "com.example.app:id/action_btn",
            className = "android.widget.Button",
            packageName = "com.example.app",
            centerX = 500,
            centerY = 800,
            clickable = true,
        )
        val recycled = node(
            id = 3,
            text = "删除",
            resourceId = "com.example.app:id/action_btn",
            className = "android.widget.Button",
            packageName = "com.example.app",
            clickable = true,
            bounds = Rect(420, 760, 580, 840),
        )
        val obs = ScreenObservation(
            packageName = "com.example.app",
            activityName = "MainActivity",
            nodes = listOf(recycled),
        )

        val result = GuiTargetMatcher.resolve(expected, obs)
        assertTrue(result is GuiTargetMatcher.Result.Replaced)
    }

    @Test
    fun `resolve rejects package change and masks pii in refusal message`() {
        val expected = GuiTargetMatcher.Identity(
            text = "继续",
            packageName = "com.example.a",
            centerX = 500,
            centerY = 500,
            clickable = true,
        )
        val obs = ScreenObservation(
            packageName = "com.example.b",
            activityName = "Other",
            nodes = emptyList(),
        )
        val pkgChanged = GuiTargetMatcher.resolve(expected, obs)
        assertTrue(pkgChanged is GuiTargetMatcher.Result.Replaced)

        val piiReplaced = GuiTargetMatcher.Result.Replaced(
            reason = "target_replaced_at_point",
            currentLabel = "绑定证件 11010519491231002X",
            currentResourceId = "",
        )
        val refusal = GuiTargetMatcher.refusalMessage(piiReplaced)
        assertFalse(refusal.contains("11010519491231002X"))
        assertTrue(refusal.contains("«身份证 ****002X»"))
    }

    @Test
    fun `auto dismiss finds safe button and blocks own package protected page and checkables`() {
        val safeDialog = ScreenObservation(
            packageName = "com.example.shop",
            activityName = "MainActivity",
            nodes = listOf(
                node(
                    id = 1,
                    text = "开启消息通知及时获取物流",
                    className = "android.widget.TextView",
                    clickable = false,
                    bounds = Rect(100, 900, 980, 980),
                ),
                node(
                    id = 2,
                    text = "以后再说",
                    className = "android.widget.Button",
                    clickable = true,
                    bounds = Rect(120, 1200, 960, 1320),
                ),
            ),
        )
        val hit = GuiAutoDismissFinder.findCandidate(
            observation = safeDialog,
            ownPackageName = "top.wkbin.taixu",
        )
        assertNotNull(hit)
        assertEquals("以后再说", hit?.label)
        assertEquals(540, hit?.centerX)
        assertEquals(1260, hit?.centerY)

        // Own app is blocked
        assertNull(
            GuiAutoDismissFinder.findCandidate(
                observation = safeDialog.copy(packageName = "top.wkbin.taixu"),
                ownPackageName = "top.wkbin.taixu",
            ),
        )

        // Protected package is blocked
        assertNull(
            GuiAutoDismissFinder.findCandidate(
                observation = safeDialog.copy(packageName = "com.google.android.permissioncontroller"),
                ownPackageName = "top.wkbin.taixu",
            ),
        )

        // Protected settings page (with protected top title) is blocked
        assertNull(
            GuiAutoDismissFinder.findCandidate(
                observation = ScreenObservation(
                    packageName = "com.android.settings",
                    activityName = "AccessibilitySettings",
                    nodes = listOf(
                        node(
                            id = 10,
                            text = "无障碍",
                            className = "android.widget.TextView",
                            bounds = Rect(40, 80, 400, 180),
                        ),
                        node(
                            id = 11,
                            text = "确定",
                            className = "android.widget.Button",
                            clickable = true,
                            bounds = Rect(120, 1200, 960, 1320),
                        ),
                    ),
                ),
                ownPackageName = "top.wkbin.taixu",
            ),
        )

        // CheckBox with matching word is blocked
        val checkableOnly = safeDialog.copy(
            nodes = listOf(
                node(
                    id = 3,
                    text = "跳过",
                    className = "android.widget.CheckBox",
                    clickable = true,
                    bounds = Rect(120, 1200, 960, 1320),
                ),
            ),
        )
        assertNull(GuiAutoDismissFinder.findCandidate(checkableOnly, ownPackageName = "top.wkbin.taixu"))
    }

    @Test
    fun `ui settle signal tracks revisions and completes event driven wait`() = runBlocking {
        UiSettleSignal.mark(packageName = "com.example.one", windowChanged = true)
        assertTrue(UiSettleSignal.hasSignal())
        assertEquals(1L, UiSettleSignal.coordinateRevision())
        assertEquals("com.example.one", UiSettleSignal.lastPackage())

        // Same package with non-window-changing event should not bump coordinate revision
        UiSettleSignal.mark(packageName = "com.example.one", windowChanged = false)
        assertEquals(1L, UiSettleSignal.coordinateRevision())

        // Package change bumps coordinate revision
        UiSettleSignal.mark(packageName = "com.example.two", windowChanged = false)
        assertEquals(2L, UiSettleSignal.coordinateRevision())
        assertEquals("com.example.two", UiSettleSignal.lastPackage())

        // No further events -> settles promptly
        assertTrue(UiSettleSignal.awaitSettled(settleWindowMs = 60L, quietMs = 40L, maxMs = 400L))

        // Event fires mid-window then stops -> waits for quiet and returns true
        val producer = launch {
            delay(25L)
            UiSettleSignal.mark(packageName = "com.example.three", windowChanged = true)
        }
        assertTrue(UiSettleSignal.awaitSettled(settleWindowMs = 150L, quietMs = 50L, maxMs = 500L))
        producer.join()
    }

    private fun node(
        id: Int,
        text: String = "",
        contentDesc: String = "",
        resourceId: String = "",
        className: String = "android.view.View",
        packageName: String = "com.example.app",
        clickable: Boolean = false,
        scrollable: Boolean = false,
        editable: Boolean = false,
        bounds: Rect = Rect(0, 0, 100, 100),
    ): GuiNode = GuiNode(
        id = id,
        text = text,
        contentDesc = contentDesc,
        resourceId = resourceId,
        className = className,
        packageName = packageName,
        clickable = clickable,
        scrollable = scrollable,
        editable = editable,
        bounds = bounds,
    )
}
