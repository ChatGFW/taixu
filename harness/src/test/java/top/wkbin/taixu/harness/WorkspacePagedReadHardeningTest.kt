package top.wkbin.taixu.harness

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.runtime.environment.HashlineAnchors

class WorkspacePagedReadHardeningTest {

    @Test
    fun `exact width CRLF line is not truncated`() {
        val dir = Files.createTempDirectory("paged-read-crlf").toFile()
        try {
            val file = File(dir, "sample.txt")
            val line = "a".repeat(32)
            file.writeText("$line\r\nsecond\r\n", Charsets.UTF_8)

            val output = readWorkspacePagedLines(
                file = file,
                displayPath = "sample.txt",
                offset = 1,
                limit = 10,
                maxLimit = 10,
                anchors = true,
                maxLineChars = 32,
            )

            assertFalse(output.contains("line truncated"))
            assertTrue(output.contains("${HashlineAnchors.anchorOf(1, line)}|$line\n"))
            assertTrue(output.contains("${HashlineAnchors.anchorOf(2, "second")}|second"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `long line truncation avoids splitting UTF-16 surrogate pair and keeps exact hash`() {
        val dir = Files.createTempDirectory("paged-read-surrogate").toFile()
        try {
            val file = File(dir, "emoji.txt")
            val rocket = "\uD83D\uDE80"
            // At maxLineChars=10, index 9 is high surrogate and index 10 is low surrogate.
            val fullLine = "abcdefghi${rocket}tail"
            file.writeText("$fullLine\n", Charsets.UTF_8)

            val output = readWorkspacePagedLines(
                file = file,
                displayPath = "emoji.txt",
                offset = 1,
                limit = 10,
                maxLimit = 10,
                anchors = true,
                maxLineChars = 10,
            )

            val expectedHash = HashlineAnchors.lineHash(fullLine)
            val dataLine = output.lines()[1]
            assertTrue("Expected prefix 1:$expectedHash|abcdefghi... in [$dataLine]",
                dataLine.startsWith("1:$expectedHash|abcdefghi... (line truncated to 10 chars)"))
            assertFalse(dataLine.any { Character.isSurrogate(it) })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `internal CR is preserved while single trailing CR is stripped`() {
        val dir = Files.createTempDirectory("paged-read-inner-cr").toFile()
        try {
            val file = File(dir, "inner_cr.txt")
            val fullLine = "left\rright"
            file.writeText("$fullLine\r\n", Charsets.UTF_8)

            val output = readWorkspacePagedLines(
                file = file,
                displayPath = "inner_cr.txt",
                offset = 1,
                limit = 10,
                maxLimit = 10,
                anchors = true,
                maxLineChars = 64,
            )

            assertEquals("1:${HashlineAnchors.lineHash(fullLine)}|$fullLine", output.split('\n')[1])
        } finally {
            dir.deleteRecursively()
        }
    }
}
