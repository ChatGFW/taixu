package top.wkbin.taixu.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityVisibilityStateTest {
    private data class EqualToken(val label: String)

    @Test
    fun `tracks distinct instances by identity even when equals matches`() {
        val state = ActivityVisibilityState<EqualToken>()
        val first = EqualToken("MainActivity")
        val second = EqualToken("MainActivity")

        state.onStarted(first)
        state.onResumed(first)
        state.onStarted(second)
        assertEquals(2, state.startedCount())
        assertEquals(1, state.resumedCount())
        assertTrue(state.inForeground.value)
        assertTrue(state.hasResumedActivity.value)

        // Repeated onStarted / onResumed for same instance is idempotent
        state.onStarted(first)
        state.onResumed(first)
        assertEquals(2, state.startedCount())
        assertEquals(1, state.resumedCount())

        state.onPaused(first)
        state.onStopped(first)
        assertEquals(1, state.startedCount())
        assertEquals(0, state.resumedCount())
        assertTrue(state.inForeground.value)
        assertFalse(state.hasResumedActivity.value)

        state.onStopped(second)
        assertFalse(state.inForeground.value)
    }

    @Test
    fun `onDestroyed clears both started and resumed without prior stop or pause`() {
        val state = ActivityVisibilityState<Any>()
        val activity = Any()

        state.onStarted(activity)
        state.onResumed(activity)
        assertTrue(state.inForeground.value)
        assertTrue(state.hasResumedActivity.value)

        state.onDestroyed(activity)
        assertEquals(0, state.startedCount())
        assertEquals(0, state.resumedCount())
        assertFalse(state.inForeground.value)
        assertFalse(state.hasResumedActivity.value)
    }
}
