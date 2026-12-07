package top.wkbin.taixu.runtime.virtualdisplay

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTaskGuidanceHubTest {
    @Test
    fun `chat guidance resumes paused and handoff tasks without bypassing confirm`() {
        val registry = PhoneTaskRegistry()
        val job = Job()
        val control = registry.start("default", job)!!

        // Pause state: chat guidance queues note and resumes task to RUNNING.
        registry.pause("default", manual = true)
        assertEquals(PhoneTaskWaitMode.PAUSE, registry.waiting.value?.mode)
        assertTrue(PhoneTaskGuidanceHub.trySubmit("改选第二个商品"))
        assertEquals(PhoneTaskState.RUNNING, control.state.value)
        assertEquals(listOf("改选第二个商品"), registry.drainGuidance("default"))
        assertTrue(registry.drainGuidance("default").isEmpty())

        // Handoff state: chat guidance also resumes and delivers guidance.
        registry.requestHandoff("default", PhoneTaskWaitMode.HANDOFF)
        assertTrue(PhoneTaskGuidanceHub.trySubmit("我登录好了，继续点提交"))
        assertEquals(PhoneTaskState.RUNNING, control.state.value)
        assertEquals(listOf("我登录好了，继续点提交"), registry.drainGuidance("default"))

        // Confirm state (sensitive payment/delete): chat text MUST NOT auto-approve!
        registry.requestHandoff("default", PhoneTaskWaitMode.CONFIRM)
        assertFalse(PhoneTaskGuidanceHub.trySubmit("允许"))
        assertEquals(PhoneTaskState.NEEDS_USER, control.state.value)

        registry.release("default", control)
        job.cancel()
    }
}
