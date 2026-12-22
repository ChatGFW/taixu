package top.wkbin.taixu.harness.compaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.ApiProtocol
import top.wkbin.taixu.harness.ChatUsage

class UsageCalibrationMeterTest {

    @Test
    fun `default ratio is conservative and EMA calibrates toward actual tokenizer ratio`() {
        val meter = UsageCalibrationMeter()
        assertEquals(UsageCalibrationMeter.DEFAULT_RATIO, meter.ratioFor("s1"), 1e-6)
        assertFalse(meter.hasAnchor("s1"))

        // estimated=1000, actual=1500 => observed=1.5; EMA = 1.2 * 0.7 + 1.5 * 0.3 = 1.29
        meter.recordActualUsage(
            sessionId = "s1",
            modelKey = "m1",
            usage = ChatUsage(inputTokens = 1_500, outputTokens = 200, reasoningTokens = 120),
            estimatedTotalTokens = 1_000,
            messageCount = 3,
        )
        assertTrue(meter.hasAnchor("s1"))
        assertEquals(1.29, meter.ratioFor("s1"), 1e-4)

        // Anchored projection uses actual input + (output - reasoning) + scaled delta.
        val projected = meter.effectiveInputTokens(
            sessionId = "s1",
            modelKey = "m1",
            currentEstimatedTotal = 1_100,
            currentMessageCount = 5,
        )
        // 1500 + (200 - 120) + ceil(100 * 1.29) = 1580 + 129 = 1709
        assertEquals(1_709, projected)
    }

    @Test
    fun `model switch falls back to scaled total estimate instead of stale anchor`() {
        val meter = UsageCalibrationMeter()
        meter.recordActualUsage(
            sessionId = "s1",
            modelKey = "claude",
            usage = ChatUsage(inputTokens = 2_000, outputTokens = 100),
            estimatedTotalTokens = 2_000,
            messageCount = 4,
        )
        val ratio = meter.ratioFor("s1")
        val projectedOtherModel = meter.effectiveInputTokens(
            sessionId = "s1",
            modelKey = "gpt",
            currentEstimatedTotal = 1_000,
            currentMessageCount = 4,
        )
        assertEquals(kotlin.math.ceil(1_000 * ratio).toInt(), projectedOtherModel)
    }

    @Test
    fun `hysteresis skips repeated compaction until context grows by margin`() {
        val meter = UsageCalibrationMeter()
        meter.markCompacted(sessionId = "s1", postCompactionTokens = 50_000)
        assertFalse(meter.hasAnchor("s1"))

        assertTrue(
            meter.shouldSkipCompactionForHysteresis(
                sessionId = "s1",
                currentTokens = 55_000,
                foldingLimit = 80_000,
                budgetTokens = 128_000,
            ),
        )
        assertFalse(
            meter.shouldSkipCompactionForHysteresis(
                sessionId = "s1",
                currentTokens = 63_000,
                foldingLimit = 80_000,
                budgetTokens = 128_000,
            ),
        )
        assertFalse(
            meter.shouldSkipCompactionForHysteresis(
                sessionId = "s1",
                currentTokens = 94_000,
                foldingLimit = 80_000,
                budgetTokens = 128_000,
            ),
        )

        meter.clearSession("s1")
        assertFalse(
            meter.shouldSkipCompactionForHysteresis(
                sessionId = "s1",
                currentTokens = 55_000,
                foldingLimit = 80_000,
                budgetTokens = 128_000,
            ),
        )
    }

    @Test
    fun `positive calibration overhead shifts folding pressure upward when actual tokens exceed estimate`() {
        val meter = UsageCalibrationMeter()
        meter.recordActualUsage(
            sessionId = "s-cal",
            modelKey = "m1",
            usage = ChatUsage(inputTokens = 100_000, outputTokens = 100),
            estimatedTotalTokens = 50_000,
            messageCount = 10,
        )
        val rawTotal = 55_000
        val calibrated = meter.effectiveInputTokens("s-cal", "m1", rawTotal, 12)
        val overhead = (calibrated - rawTotal).coerceAtLeast(0)
        assertTrue("expected substantial positive calibration overhead, got $overhead", overhead > 40_000)
    }

    @Test
    fun `anthropic cache read and write tokens are counted in calibration anchor`() {
        val meter = UsageCalibrationMeter()
        meter.recordActualUsage(
            sessionId = "s-anth",
            modelKey = "claude",
            usage = ChatUsage(inputTokens = 100, outputTokens = 50, cacheReadTokens = 9_900, cacheWriteTokens = 0),
            estimatedTotalTokens = 10_000,
            messageCount = 6,
            protocol = ApiProtocol.ANTHROPIC,
        )
        // observedRatio = 10000/10000 = 1.0 => EMA = 1.2 * 0.7 + 1.0 * 0.3 = 1.14 (not collapsed to 0.6)
        assertEquals(1.14, meter.ratioFor("s-anth"), 1e-4)
        val projected = meter.effectiveInputTokens("s-anth", "claude", 10_000, 6)
        assertEquals(10_050, projected)
    }
}
