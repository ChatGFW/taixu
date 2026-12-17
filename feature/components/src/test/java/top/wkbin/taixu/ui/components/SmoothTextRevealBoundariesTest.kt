package top.wkbin.taixu.ui.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothTextRevealBoundariesTest {

    @Test
    fun `graphemeBoundaries keeps ZWJ emoji and combining marks atomic`() {
        val text = "Hi👩\u200D🔬e\u0301"
        val boundaries = graphemeBoundaries(text)
        val pieces = (0 until boundaries.lastIndex).map { idx ->
            text.substring(boundaries[idx], boundaries[idx + 1])
        }
        assertEquals(listOf("H", "i", "👩\u200D🔬", "e\u0301"), pieces)
    }

    @Test
    fun `updateGraphemeBoundaries matches full scan on appended ZWJ extension`() {
        val prefix = "A👩"
        val full = "A👩\u200D🔬B"
        val prevBoundaries = graphemeBoundaries(prefix)
        val updated = updateGraphemeBoundaries(prefix, prevBoundaries, full)
        assertArrayEquals(graphemeBoundaries(full), updated)
    }

    @Test
    fun `mapProgressAcrossAtomicChange stays monotonic when formula closes into atomic span`() {
        val text = "设\$x+y\$成立"
        val spans = listOf(RevealAtomicSpan(start = 1, end = 6))
        val boundaries = graphemeBoundariesWithAtomicSpans(text, spans)
        // 若旧进度原本停在公式内部偏移 3，闭合为原子区间后直接推进到公式结尾，不回退重打
        val mapped = mapProgressAcrossAtomicChange(boundaries, oldCharOffset = 3, oldFraction = 0.5f)
        assertEquals(2f, mapped, 0.001f)
    }

    @Test
    fun `adaptive reveal speed accelerates proportionally with backlog`() {
        assertEquals(36f, smoothRevealSpeed(1f), 0.001f)
        assertTrue(smoothRevealSpeed(100f) >= 500f)
        val advanced = advanceSmoothReveal(current = 0f, target = 100f, elapsedSeconds = 0.016f, totalBacklog = 100f)
        assertTrue(advanced > 1f)
    }
}
