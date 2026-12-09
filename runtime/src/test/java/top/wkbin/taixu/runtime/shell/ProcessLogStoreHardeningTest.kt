package top.wkbin.taixu.runtime.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessLogStoreHardeningTest {
    private val rocket = "\uD83D\uDE80"

    private fun hasLoneSurrogate(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c.isHighSurrogate() && (i + 1 >= text.length || !text[i + 1].isLowSurrogate())) return true
            if (c.isLowSurrogate() && (i - 1 < 0 || !text[i - 1].isHighSurrogate())) return true
        }
        return false
    }

    @Test
    fun `append tail truncation avoids lone low surrogate and deterministic clock evicts idle entry`() {
        var nowMs = 1_000L
        val store = ProcessLogStore(maxLineChars = 10, retentionMillis = 500L, clock = { nowMs })
        // 12 chars: "a" + rocket (indices 1,2) + "123456789" -> tail(10) starts at index 2 (low surrogate!)
        store.append("job1", "a${rocket}123456789")
        val lines = store.get("job1")
        assertEquals(1, lines.size)
        assertEquals("123456789", lines.single())
        assertFalse(hasLoneSurrogate(lines.single()))

        nowMs = 1_600L
        store.prune()
        assertTrue(store.get("job1").isEmpty())
    }
}
