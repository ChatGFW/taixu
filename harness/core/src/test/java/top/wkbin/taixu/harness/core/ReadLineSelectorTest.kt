package top.wkbin.taixu.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadLineSelectorTest {

    @Test
    fun `parses conflicts raw single range plus count and merged multi ranges`() {
        assertEquals(ReadLineSelector.Raw, ReadLineSelector.parse(":raw"))
        assertEquals(ReadLineSelector.Conflicts(), ReadLineSelector.parse("conflicts"))
        assertEquals(
            ReadLineSelector.Ranges(listOf(IntLineRange(50, 50))),
            ReadLineSelector.parse("50"),
        )
        assertEquals(
            ReadLineSelector.Ranges(listOf(IntLineRange(50, 199))),
            ReadLineSelector.parse(":50+150"),
        )
        assertEquals(
            ReadLineSelector.Ranges(listOf(IntLineRange(5, 20), IntLineRange(960, 973))),
            ReadLineSelector.parse("12-20, 5-12, 960-973"),
        )
    }

    @Test
    fun `splits inline path selector without breaking windows drive paths`() {
        val (p1, s1) = ReadLineSelector.splitInlinePathSelector("src/Main.kt:conflicts")
        assertEquals("src/Main.kt", p1)
        assertEquals(ReadLineSelector.Conflicts(), s1)

        val (p2, s2) = ReadLineSelector.splitInlinePathSelector("C:/repo/Main.kt")
        assertEquals("C:/repo/Main.kt", p2)
        assertNull(s2)
    }

    @Test
    fun `extracts conflict ranges with context and merges nearby blocks`() {
        val lines = listOf(
            "line 1",
            "line 2",
            "<<<<<<< HEAD",
            "val a = 1",
            "=======",
            "val a = 2",
            ">>>>>>> feature",
            "line 8",
            "line 9",
        )
        val (count, ranges) = ReadLineSelector.extractConflictRanges(lines, contextLines = 1)
        assertEquals(1, count)
        assertEquals(listOf(IntLineRange(2, 8)), ranges)
        assertTrue(ranges.single().lineCount == 7)
    }
}
