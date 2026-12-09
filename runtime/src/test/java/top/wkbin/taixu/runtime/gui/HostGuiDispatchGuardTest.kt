package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostGuiDispatchGuardTest {

    @Before
    fun setUp() {
        UiSettleSignal.resetForTest()
    }

    @After
    fun tearDown() {
        UiSettleSignal.resetForTest()
    }

    @Test
    fun `resolveBeforeClick skips reObserve when revision is unchanged`() = runBlocking {
        var observedCount = 0
        val expected = GuiTargetMatcher.Identity(
            text = "发送",
            resourceId = "com.example:id/send",
            packageName = "com.example",
            centerX = 900,
            centerY = 1800,
            clickable = true,
        )

        val decision = HostGuiDispatchGuard.resolveBeforeClick(
            expected = expected,
            observedRevision = 3L,
            currentRevision = 3L,
            reObserve = {
                observedCount++
                Result.failure(AssertionError("should not re-observe"))
            },
        )

        assertEquals(0, observedCount)
        assertTrue(decision is HostGuiDispatchGuard.DispatchDecision.Click)
        val click = decision as HostGuiDispatchGuard.DispatchDecision.Click
        assertEquals(900, click.x)
        assertEquals(1800, click.y)
        assertFalse(click.drifted)
    }

    @Test
    fun `resolveBeforeClick reResolves drift when revision changes`() = runBlocking {
        val expected = GuiTargetMatcher.Identity(
            text = "发送",
            resourceId = "com.example:id/send",
            className = "android.widget.Button",
            packageName = "com.example",
            centerX = 900,
            centerY = 1800,
            clickable = true,
        )
        val driftedObs = ScreenObservation(
            packageName = "com.example",
            activityName = "ChatActivity",
            nodes = listOf(
                GuiNode(
                    id = 1,
                    text = "发送",
                    contentDesc = "",
                    resourceId = "com.example:id/send",
                    className = "android.widget.Button",
                    packageName = "com.example",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(820, 1710, 980, 1790), // center=(900, 1750)
                ),
            ),
        )

        val decision = HostGuiDispatchGuard.resolveBeforeClick(
            expected = expected,
            observedRevision = 1L,
            currentRevision = 2L,
            reObserve = { Result.success(driftedObs) },
        )

        assertTrue(decision is HostGuiDispatchGuard.DispatchDecision.Click)
        val click = decision as HostGuiDispatchGuard.DispatchDecision.Click
        assertEquals(900, click.x)
        assertEquals(1750, click.y)
        assertTrue(click.drifted)
    }

    @Test
    fun `resolveBeforeClick refuses replaced overlay and reObserve failures`() = runBlocking {
        val expected = GuiTargetMatcher.Identity(
            text = "继续",
            resourceId = "com.example:id/next",
            className = "android.widget.Button",
            packageName = "com.example",
            centerX = 500,
            centerY = 1200,
            clickable = true,
        )
        val replacedObs = ScreenObservation(
            packageName = "com.example",
            activityName = "Dialog",
            nodes = listOf(
                GuiNode(
                    id = 2,
                    text = "绑定证件 11010519491231002X",
                    contentDesc = "",
                    resourceId = "com.example:id/dialog_ok",
                    className = "android.widget.Button",
                    packageName = "com.example",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(300, 1140, 700, 1260),
                ),
            ),
        )

        val replacedDecision = HostGuiDispatchGuard.resolveBeforeClick(
            expected = expected,
            observedRevision = 1L,
            currentRevision = 2L,
            reObserve = { Result.success(replacedObs) },
        )
        assertTrue(replacedDecision is HostGuiDispatchGuard.DispatchDecision.Refused)
        val msg = (replacedDecision as HostGuiDispatchGuard.DispatchDecision.Refused).message
        assertFalse(msg.contains("11010519491231002X"))
        assertTrue(msg.contains("«身份证 ****002X»"))

        val failedDecision = HostGuiDispatchGuard.resolveBeforeClick(
            expected = expected,
            observedRevision = 1L,
            currentRevision = 2L,
            reObserve = { Result.failure(IllegalStateException("dump timeout")) },
        )
        assertTrue(failedDecision is HostGuiDispatchGuard.DispatchDecision.Refused)
        assertTrue((failedDecision as HostGuiDispatchGuard.DispatchDecision.Refused).message.contains("dump timeout"))
    }

    @Test
    fun `awaitNextChange wakes immediately when settle signal marks change`() = runBlocking {
        val trigger = launch {
            delay(20L)
            UiSettleSignal.mark(packageName = "com.example.target", windowChanged = true)
        }
        val changed = UiSettleSignal.awaitNextChange(timeoutMs = 500L)
        trigger.join()
        assertTrue(changed)
        assertEquals("com.example.target", UiSettleSignal.lastPackage())
        assertFalse(UiSettleSignal.awaitNextChange(timeoutMs = 30L))
    }
}
