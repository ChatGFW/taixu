package top.wkbin.taixu.harness.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFormatStyleAndBomTest {

    @Test
    fun `detectLineEndings handles majority CRLF and long first line beyond sample window`() {
        assertEquals(LineEndingStyle.CRLF, TextFormatStyle.detectLineEndings("a\r\nb\r\nc\n"))
        assertEquals(LineEndingStyle.LF, TextFormatStyle.detectLineEndings("a\nb\nc\r\n"))

        val longFirstLineCrlf = "x".repeat(5000) + "\r\nsecond\r\n"
        val longFirstLineLf = "x".repeat(5000) + "\nsecond\n"
        assertEquals(LineEndingStyle.CRLF, TextFormatStyle.detectLineEndings(longFirstLineCrlf))
        assertEquals(LineEndingStyle.LF, TextFormatStyle.detectLineEndings(longFirstLineLf))
    }

    @Test
    fun `extractForEdit and restoreFileText preserve BOM and avoid doubling CRLF`() {
        val raw = "\uFEFFline1\r\nline2\uFEFFtail\r\n"
        val (meta, body) = TextFormatStyle.extractForEdit(raw)
        assertTrue(meta.hasBom)
        assertEquals(LineEndingStyle.CRLF, meta.lineEndings)
        assertFalse(body.startsWith("\uFEFF"))

        val edited = body.replace("line1", "updated1")
        val restored = TextFormatStyle.restoreFileText(edited, meta)
        assertEquals("\uFEFFupdated1\r\nline2\uFEFFtail\r\n", restored)
        assertFalse(restored.contains("\r\r\n"))
    }

    @Test
    fun `TextReplacerEngine matches line one and preserves leading UTF8 BOM`() {
        val content = "\uFEFFpackage demo\r\nval a = 1\r\n"
        val result = TextReplacerEngine.replace(
            content = content,
            oldText = "package demo\nval a = 1",
            newText = "package demo\nval a = 2",
        )
        assertEquals("\uFEFFpackage demo\r\nval a = 2\r\n", result.updated)
        assertEquals(1, result.replacements)
    }
}
