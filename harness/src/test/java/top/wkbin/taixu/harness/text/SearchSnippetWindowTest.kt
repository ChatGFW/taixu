package top.wkbin.taixu.harness.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSnippetWindowTest {

    private fun hasLoneSurrogate(text: String): Boolean {
        for (i in text.indices) {
            val ch = text[i]
            if (ch.isHighSurrogate() && (i + 1 >= text.length || !text[i + 1].isLowSurrogate())) return true
            if (ch.isLowSurrogate() && (i == 0 || !text[i - 1].isHighSurrogate())) return true
        }
        return false
    }

    @Test
    fun `extract centers snippet on match collapses whitespace and adds ellipsis`() {
        val rocket = "\uD83D\uDE80"
        val body = "  " + rocket.repeat(30) + "\n\t  prefix_word   " + "NEEDLE_TOKEN" + "   " + rocket.repeat(30) + "  "
        val snippet = SearchSnippetWindow.extract(body, query = "needle_token", maxChars = 32)

        assertTrue(snippet.contains("NEEDLE_TOKEN"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertFalse(hasLoneSurrogate(snippet))
        assertFalse(snippet.contains('\n'))
        assertFalse(snippet.contains("  "))
    }

    @Test
    fun `extract keeps short text intact and handles maxChars of one`() {
        assertEquals("hello world", SearchSnippetWindow.extract("  hello \n  world  ", query = "world", maxChars = 80))
        assertEquals("…", SearchSnippetWindow.extract("abcdef", query = "def", maxChars = 1))
    }

    @Test
    fun `excerptAround respects surrogate boundaries on both start and end`() {
        val ext = "\uD840\uDC00"
        val line = ext.repeat(10) + "HIT" + ext.repeat(10)
        val matchPos = line.indexOf("HIT")
        // contextBefore=5 from index 20 -> lands at 15 (odd -> low surrogate of ext pair)
        // maxChars=9 -> 15+1=16 to 25 -> ends cleanly without splitting trailing ext pair
        val excerpt = SearchSnippetWindow.excerptAround(line, matchOffset = matchPos, contextBefore = 5, maxChars = 9)
        assertTrue(excerpt.contains("HIT"))
        assertFalse(hasLoneSurrogate(excerpt))
    }
}
