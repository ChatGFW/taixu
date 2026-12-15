package top.wkbin.taixu.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaiXuHapticsTest {

    @Test
    fun `classifies hardware motor tiers and restricts fine beats to linear motors`() {
        val composed = classifyVibratorTier(sdkInt = 34, hasComposedPrimitives = true, hasTunedEffects = true, hasAmplitudeControl = true)
        assertEquals(HapticMotorTier.COMPOSED, composed)
        assertTrue(composed.supportsFineBeats)

        val tuned = classifyVibratorTier(sdkInt = 31, hasComposedPrimitives = false, hasTunedEffects = true, hasAmplitudeControl = true)
        assertEquals(HapticMotorTier.TUNED, tuned)
        assertTrue(tuned.supportsFineBeats)

        val amplitude = classifyVibratorTier(sdkInt = 31, hasComposedPrimitives = false, hasTunedEffects = false, hasAmplitudeControl = true)
        assertEquals(HapticMotorTier.AMPLITUDE, amplitude)
        assertFalse(amplitude.supportsFineBeats)

        val basic = classifyVibratorTier(sdkInt = 29, hasComposedPrimitives = true, hasTunedEffects = true, hasAmplitudeControl = false)
        assertEquals(HapticMotorTier.BASIC, basic)
        assertFalse(basic.supportsFineBeats)
    }

    @Test
    fun `throttles detent ticks to 35ms on linear motors and suppresses on rotary motors`() {
        assertTrue(shouldEmitDetent(HapticMotorTier.COMPOSED, nowMs = 100L, lastDetentMs = 0L))
        assertFalse(shouldEmitDetent(HapticMotorTier.COMPOSED, nowMs = 120L, lastDetentMs = 100L))
        assertTrue(shouldEmitDetent(HapticMotorTier.TUNED, nowMs = 135L, lastDetentMs = 100L))
        assertFalse(shouldEmitDetent(HapticMotorTier.AMPLITUDE, nowMs = 500L, lastDetentMs = 0L))
        assertFalse(shouldEmitDetent(HapticMotorTier.BASIC, nowMs = 500L, lastDetentMs = 0L))
    }
}
