package top.wkbin.taixu.harness.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnicodeTruncationTest {

    private fun hasLoneSurrogate(text: String): Boolean {
        for (i in text.indices) {
            val ch = text[i]
            if (ch.isHighSurrogate() && (i + 1 >= text.length || !text[i + 1].isLowSurrogate())) return true
            if (ch.isLowSurrogate() && (i == 0 || !text[i - 1].isHighSurrogate())) return true
        }
        return false
    }

    @Test
    fun `head tail and overlong fold never leave lone UTF16 surrogates`() {
        val rocket = "\uD83D\uDE80"
        val extCjk = "\uD840\uDC00"
        val line = "a" + rocket.repeat(10) + extCjk.repeat(10)

        val headCut = keepHeadWholeLines(line, 4) // index 4 lands right inside second rocket pair
        assertEquals("a$rocket", headCut)
        assertFalse(hasLoneSurrogate(headCut))

        val tailCut = keepTailWholeLines(line, 3) // start = len - 3 lands on low surrogate
        assertEquals(extCjk, tailCut)
        assertFalse(hasLoneSurrogate(tailCut))

        val longEmojiLine = "p" + rocket.repeat(1200) + "z"
        val folded = foldOverlongLines(longEmojiLine, maxLineChars = 500)
        assertTrue(folded.contains("单行内容过长已折叠"))
        assertFalse(hasLoneSurrogate(folded))
    }

    @Test
    fun `unicodeCodePointCount counts surrogate pairs as single code points`() {
        val sample = "hi\uD83D\uDE80中\uD840\uDC00!"
        assertEquals(6, unicodeCodePointCount(sample))
        assertEquals(sample.codePointCount(0, sample.length), unicodeCodePointCount(sample))
    }
}
