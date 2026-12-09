package top.wkbin.taixu.runtime.environment

import org.junit.Assert.assertEquals
import org.junit.Test

class HashlineEqualWidthPatchTest {

    @Test
    fun `equal-width multi-line replace updates lines in place preserving LF and CRLF`() {
        val lfContent = "a\nb\nc\nd\n"
        val opsLf = listOf(
            HashlineAnchors.Op(
                op = HashlineAnchors.Kind.REPLACE,
                start = HashlineAnchors.anchorOf(2, "b"),
                end = HashlineAnchors.anchorOf(3, "c"),
                content = "B\nC",
            ),
        )
        val lfResult = HashlineAnchors.apply(lfContent, opsLf)
        assertEquals("a\nB\nC\nd\n", lfResult.updated)
        assertEquals(2, lfResult.linesRemoved)
        assertEquals(2, lfResult.linesAdded)

        val crlfContent = "1\r\n2\r\n3\r\n4\r\n"
        val opsCrlf = listOf(
            HashlineAnchors.Op(
                op = HashlineAnchors.Kind.REPLACE,
                start = HashlineAnchors.anchorOf(2, "2\r"),
                end = HashlineAnchors.anchorOf(3, "3\r"),
                content = "two\nthree",
            ),
        )
        val crlfResult = HashlineAnchors.apply(crlfContent, opsCrlf)
        assertEquals("1\r\ntwo\r\nthree\r\n4\r\n", crlfResult.updated)
    }

    @Test
    fun `unequal-width replace and delete keep expected order and line deltas`() {
        val content = "l1\nl2\nl3\nl4\nl5"
        val result = HashlineAnchors.apply(
            content,
            listOf(
                HashlineAnchors.Op(
                    op = HashlineAnchors.Kind.REPLACE,
                    start = HashlineAnchors.anchorOf(2, "l2"),
                    end = HashlineAnchors.anchorOf(3, "l3"),
                    content = "x\ny\nz",
                ),
                HashlineAnchors.Op(
                    op = HashlineAnchors.Kind.DELETE,
                    start = HashlineAnchors.anchorOf(5, "l5"),
                ),
            ),
        )
        assertEquals("l1\nx\ny\nz\nl4", result.updated)
        assertEquals(3, result.linesRemoved)
        assertEquals(3, result.linesAdded)
    }
}
