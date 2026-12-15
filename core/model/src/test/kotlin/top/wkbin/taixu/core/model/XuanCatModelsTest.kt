package top.wkbin.taixu.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XuanCatModelsTest {

    @Test
    fun `display mode parses ids with island fallback`() {
        assertEquals(XuanCatDisplayMode.ISLAND, XuanCatDisplayMode.fromId(null))
        assertEquals(XuanCatDisplayMode.ISLAND, XuanCatDisplayMode.fromId("unknown"))
        assertEquals(XuanCatDisplayMode.PET, XuanCatDisplayMode.fromId("pet"))
        assertEquals(XuanCatDisplayMode.BOTH, XuanCatDisplayMode.fromId("BOTH"))
    }

    @Test
    fun `capture visibility hides overlay only when enabled and hidden flag set`() {
        val hidden = resolveXuanCatState(
            workflowActive = true,
            workflowPhaseName = "ACTING",
            workflowStepLabel = "点击按钮",
            workflowOverlayVisible = false,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 14,
        )
        assertTrue(hidden.hiddenForCapture)
        assertEquals(XuanCatMood.WORKING, hidden.mood)

        val visibleWhenDisabled = resolveXuanCatState(
            workflowActive = true,
            workflowPhaseName = "ACTING",
            workflowStepLabel = "点击按钮",
            workflowOverlayVisible = false,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = false,
            hourOfDay = 14,
        )
        assertFalse(visibleWhenDisabled.hiddenForCapture)
    }

    @Test
    fun `state resolution follows mood priority chain`() {
        val vadFirst = resolveXuanCatState(
            workflowActive = true,
            workflowPhaseName = "ACTING",
            workflowStepLabel = "执行中",
            workflowOverlayVisible = true,
            agentRunning = true,
            agentThinking = true,
            agentStatus = "思考中",
            vadSpeaking = true,
            pettingBoost = true,
            hideDuringCapture = true,
            hourOfDay = 2,
        )
        assertEquals(XuanCatMood.LISTENING, vadFirst.mood)
        assertTrue(vadFirst.active)

        val failed = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = "FAILED",
            workflowStepLabel = "网络超时",
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 15,
        )
        assertEquals(XuanCatMood.ALERT, failed.mood)
        assertFalse(failed.active)

        val petting = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = true,
            hideDuringCapture = true,
            hourOfDay = 2,
        )
        assertEquals(XuanCatMood.HAPPY, petting.mood)

        val sleeping = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 3,
        )
        assertEquals(XuanCatMood.SLEEPING, sleeping.mood)
        assertFalse(sleeping.active)

        val idle = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 15,
        )
        assertEquals(XuanCatMood.IDLE, idle.mood)
        assertFalse(idle.active)
    }

    @Test
    fun `pending approvals take priority over running tasks and show count`() {
        val single = resolveXuanCatState(
            workflowActive = true,
            workflowPhaseName = "ACTING",
            workflowStepLabel = "执行中",
            workflowOverlayVisible = true,
            agentRunning = true,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 14,
            pendingApprovalsCount = 1,
        )
        assertEquals(XuanCatMood.ALERT, single.mood)
        assertEquals("等你批准喵", single.statusText)
        assertTrue(single.active)

        val multi = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 14,
            pendingApprovalsCount = 3,
        )
        assertEquals(XuanCatMood.ALERT, multi.mood)
        assertEquals("有 3 项待批准", multi.statusText)
        assertTrue(multi.active)
    }

    @Test
    fun `overlay stays awake at five in the morning outside midnight hours`() {
        val inAppAtFive = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 5,
            isOverlay = false,
        )
        assertEquals(XuanCatMood.SLEEPING, inAppAtFive.mood)

        val overlayAtFive = resolveXuanCatState(
            workflowActive = false,
            workflowPhaseName = null,
            workflowStepLabel = null,
            workflowOverlayVisible = true,
            agentRunning = false,
            agentThinking = false,
            agentStatus = null,
            vadSpeaking = false,
            pettingBoost = false,
            hideDuringCapture = true,
            hourOfDay = 5,
            isOverlay = true,
        )
        assertEquals(XuanCatMood.IDLE, overlayAtFive.mood)
    }
}
