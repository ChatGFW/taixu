package top.wkbin.taixu.runtime.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TerminalTranscriptStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `strips ansi sequences caps trailing lines skips blank and prunes excess snapshots`() {
        val dir = tempFolder.newFolder("term_snapshots")
        val store = TerminalTranscriptStore(dir)

        // 空白输出不落盘
        assertNull(store.save("s-blank", "Shell", "ubuntu", "/workspace", "\u001B[32m   \n\n\u001B[0m"))

        val rawLines = (1..100).joinToString("\n") { i ->
            "\u001B[36mline-$i\u001B[0m"
        }
        val saved = store.save("s1", "Dev", "ubuntu", "/workspace/app", rawLines, nowMs = 1000L)
        assertNotNull(saved)
        assertFalse(saved!!.tailText.contains("\u001B"))
        val keptLines = saved.tailText.lines()
        assertEquals(TerminalTranscriptStore.MAX_TAIL_LINES, keptLines.size)
        assertEquals("line-21", keptLines.first())
        assertEquals("line-100", keptLines.last())

        // 写入 12 个快照，应自动按时间淘汰最旧，仅保留 MAX_SNAPSHOTS=10
        repeat(12) { idx ->
            store.save(
                sessionId = "sess-$idx",
                label = "S$idx",
                distroId = "ubuntu",
                workingDirectory = "/workspace",
                rawTranscript = "output-$idx",
                nowMs = 2000L + idx,
            )
        }
        val list = store.listRecent()
        assertEquals(TerminalTranscriptStore.MAX_SNAPSHOTS, list.size)
        assertEquals("sess-11", list.first().sessionId)

        assertTrue(store.delete("sess-11"))
        assertEquals(TerminalTranscriptStore.MAX_SNAPSHOTS - 1, store.listRecent().size)
        store.clearAll()
        assertTrue(store.listRecent().isEmpty())
    }
}
