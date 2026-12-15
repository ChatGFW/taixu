package top.wkbin.taixu.runtime.gui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuiTaskJournalTest {

    @Test
    fun `clean mark and clear lifecycle leaves empty journal and no refusal`() {
        var persisted: String? = null
        val journal = GuiTaskJournal(
            read = { persisted },
            commit = { persisted = it; true },
            processInstance = "00000000-0000-4000-8000-000000000001",
            clock = { 1234L },
        )

        assertNull(journal.refusal())
        assertEquals(GuiTaskJournal.State.READY, journal.status().state)

        val entry = journal.createEntry(taskId = 10L, lifecycle = 1L)
        assertTrue(journal.mark(entry))
        assertTrue(journal.mark(entry)) // idempotent re-mark
        assertTrue(persisted!!.contains(entry.token))

        assertTrue(journal.clear(entry))
        assertNull(journal.refusal())
        assertFalse(persisted.orEmpty().contains(entry.token))
        assertEquals(0, journal.status().interruptedCount)
    }

    @Test
    fun `interrupted entry from prior process surfaces notice without blocking new marks and clears on acknowledge`() {
        var persisted: String? = null
        val oldJournal = GuiTaskJournal(
            read = { persisted },
            commit = { persisted = it; true },
            processInstance = "00000000-0000-4000-8000-000000000001",
            clock = { 10_000L },
        )
        val dangling = oldJournal.createEntry(
            taskId = 7L,
            lifecycle = 3L,
            tool = "virtual_screen_tap",
            action = "open \"secret_token\" https://example.com/private/path?k=1",
        )
        assertTrue(oldJournal.mark(dangling))

        val restarted = GuiTaskJournal(
            read = { persisted },
            commit = { persisted = it; true },
            processInstance = "00000000-0000-4000-8000-000000000002",
            clock = { 20_000L },
        )
        assertNull(restarted.refusal())
        val notice = restarted.interruptionNotice()
        assertNotNull(notice)
        assertTrue(notice!!.contains("virtual_screen_tap"))
        assertFalse(notice.contains("secret_token"))
        assertFalse(notice.contains("/private/path"))

        val status = restarted.status()
        assertEquals(GuiTaskJournal.State.READY, status.state)
        assertEquals(1, status.interruptedCount)
        assertNotNull(status.batchToken)

        // 不阻塞后续任务，同时允许确认清除旧中断提示
        val fresh = restarted.createEntry(taskId = 8L, lifecycle = 1L)
        assertTrue(restarted.mark(fresh))
        assertTrue(persisted!!.contains(fresh.token))

        assertFalse(restarted.acknowledge("wrong-token"))
        assertTrue(restarted.acknowledge(status.batchToken!!))
        assertNull(restarted.interruptionNotice())
        assertTrue(persisted!!.contains(fresh.token))
        assertFalse(persisted.orEmpty().contains(dangling.token))
    }

    @Test
    fun `decodes legacy five-key records and evicts oldest stale prior record when full`() {
        val staleProc = "aaaaaaaa-0000-4000-8000-000000000001"
        val currentProc = "bbbbbbbb-0000-4000-8000-000000000002"
        val entriesJson = (1..256).joinToString(",") { idx ->
            val token = String.format("00000000-0000-4000-8000-%012d", idx)
            """{"token":"$token","processInstance":"$staleProc","taskId":$idx,"lifecycle":1,"startedAt":$idx}"""
        }
        var persisted: String? = """{"version":1,"records":[$entriesJson]}"""
        val journal = GuiTaskJournal(
            read = { persisted },
            commit = { persisted = it; true },
            processInstance = currentProc,
        )
        assertNull(journal.refusal())
        assertEquals(256, journal.status().interruptedCount)
        val fresh = journal.createEntry(taskId = 300L, lifecycle = 1L)
        assertTrue(journal.mark(fresh))
        val updated = persisted.orEmpty()
        assertFalse(updated.contains("00000000-0000-4000-8000-000000000001"))
        assertTrue(updated.contains(fresh.token))
    }

    @Test
    fun `corrupt json enters CORRUPT state rejects retryStorage and resets on acknowledge`() {
        var persisted: String? = "{not valid json"
        val journal = GuiTaskJournal(
            read = { persisted },
            commit = { persisted = it; true },
            processInstance = "00000000-0000-4000-8000-000000000001",
        )

        assertEquals(GuiTaskJournal.STORAGE_MESSAGE, journal.refusal())
        val status = journal.status()
        assertEquals(GuiTaskJournal.State.CORRUPT, status.state)
        assertNotNull(status.batchToken)
        assertFalse(journal.retryStorage())

        assertTrue(journal.acknowledge(status.batchToken!!))
        assertNull(journal.refusal())
        assertEquals(GuiTaskJournal.State.READY, journal.status().state)
    }

    @Test
    fun `transient read and commit failures track failedClears and recover on retryStorage`() {
        var allowRead = false
        var allowCommit = false
        var persisted: String? = null
        val journal = GuiTaskJournal(
            read = { if (allowRead) persisted else error("disk busy") },
            commit = {
                if (!allowCommit) false
                else {
                    persisted = it
                    true
                }
            },
            processInstance = "00000000-0000-4000-8000-000000000001",
        )

        assertEquals(GuiTaskJournal.STORAGE_MESSAGE, journal.refusal())
        assertEquals(GuiTaskJournal.State.ERROR, journal.status().state)
        assertFalse(journal.retryStorage())

        allowRead = true
        assertTrue(journal.retryStorage())
        assertEquals(GuiTaskJournal.State.READY, journal.status().state)

        // Commit fails on clear -> stays in ERROR until commit recovers
        val e1 = journal.createEntry(taskId = 1L, lifecycle = 1L)
        assertFalse(journal.clear(e1))
        assertEquals(GuiTaskJournal.State.ERROR, journal.status().state)

        allowCommit = true
        assertTrue(journal.clear(e1))
        assertNull(journal.refusal())
        assertEquals(GuiTaskJournal.State.READY, journal.status().state)
    }

    @Test
    fun `strict schema decoder rejects unknown keys negative timestamps and bad uuids`() {
        val badCases = listOf(
            """{"version":2,"records":[]}""",
            """{"version":1,"records":[],"extra":true}""",
            """{"version":1,"records":[{"token":"not-uuid","processInstance":"00000000-0000-4000-8000-000000000001","taskId":1,"lifecycle":1,"startedAt":1}]}""",
            """{"version":1,"records":[{"token":"00000000-0000-4000-8000-000000000002","processInstance":"00000000-0000-4000-8000-000000000001","taskId":-1,"lifecycle":1,"startedAt":1}]}""",
        )
        for (raw in badCases) {
            val journal = GuiTaskJournal(
                read = { raw },
                commit = { true },
                processInstance = "00000000-0000-4000-8000-000000000001",
            )
            assertFalse(journal.load())
            assertEquals(GuiTaskJournal.State.CORRUPT, journal.status().state)
        }
    }
}
