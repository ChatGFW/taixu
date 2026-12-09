package top.wkbin.taixu.harness.text

import kotlin.text.Charsets.UTF_8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileReferenceRankerTest {

    @Test
    fun `rank prefers exact basename over prefix over basename substring over parent path`() {
        val candidates = listOf(
            FileCandidate("src/config/handler.kt"),
            FileCandidate("src/other/my_config_helper.kt"),
            FileCandidate("src/other/config_loader.kt"),
            FileCandidate("docs/config", isDirectory = true),
            FileCandidate("config"),
            FileCandidate(".env"),
            FileCandidate("sub/.hidden_config"),
        )

        // Hidden paths filtered out when query does not start with '.'
        val ranked = FileReferenceRanker.rank(candidates, query = "config", maxResults = 10)
        assertEquals(
            listOf(
                "docs/config",              // exact basename + directory bonus (1010)
                "config",                   // exact basename (1000)
                "src/other/config_loader.kt", // basename prefix (900)
                "src/other/my_config_helper.kt", // basename contains (700)
                "src/config/handler.kt",    // path contains (400)
            ),
            ranked.map { it.path },
        )

        // Explicit dot query reveals hidden dot files
        val dotRanked = FileReferenceRanker.rank(candidates, query = ".env", maxResults = 10)
        assertEquals(listOf(".env"), dotRanked.map { it.path })
    }

    @Test
    fun `fallbackSessionTitle caps words and respects UTF8 byte limit without surrogate split`() {
        assertEquals(
            "One Two Three",
            FileReferenceRanker.fallbackSessionTitle("  One   Two\nThree   Four Five ", maxWords = 3, maxUtf8Bytes = 100),
        )

        // Each rocket is 4 UTF-8 bytes; 10 bytes can fit at most 2 rockets (8 bytes), not 2.5
        val rockets = "\uD83D\uDE80".repeat(5)
        val truncated = FileReferenceRanker.fallbackSessionTitle(rockets, maxWords = 5, maxUtf8Bytes = 10)
        assertEquals("\uD83D\uDE80\uD83D\uDE80", truncated)
        assertTrue(truncated.toByteArray(UTF_8).size <= 10)
        assertFalse(truncated.last().isHighSurrogate())
    }
}
