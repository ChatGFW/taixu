package top.wkbin.taixu.runtime.gui

import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuiTaskJournalStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `persists across simulated crash blocks resume until acknowledged and recovers corrupt files`() {
        val journalFile = File(tempFolder.newFolder("journal"), "phone-task-journal.json")
        val procA = UUID.randomUUID().toString()
        val procB = UUID.randomUUID().toString()

        // 进程 A 启动任务并落盘标记，但未调用 endTask（模拟强杀/崩溃）
        val storeA = GuiTaskJournalStore(journalFile, processInstance = procA, clock = { 1_000L })
        assertNull(storeA.checkRefusal())
        val entryA = storeA.beginTask(taskId = 42L, lifecycle = 1L)
        assertNotNull(entryA)
        assertTrue(journalFile.isFile)

        // 重启后新进程 B 必须拦截任何未核对的后续任务
        val storeB = GuiTaskJournalStore(journalFile, processInstance = procB, clock = { 2_000L })
        assertEquals(GuiTaskJournal.INTERRUPTION_MESSAGE, storeB.checkRefusal())
        val blocked = storeB.beginTask(taskId = 43L, lifecycle = 1L)
        assertNull(blocked)

        val status = storeB.status()
        assertEquals(GuiTaskJournal.State.READY, status.state)
        assertEquals(1, status.interruptedCount)
        assertNotNull(status.batchToken)

        // 确认中断提醒后，清理遗留标记并允许正常启动和正常结束任务
        assertTrue(storeB.acknowledge(status.batchToken!!))
        assertNull(storeB.checkRefusal())
        val entryB = storeB.beginTask(taskId = 44L, lifecycle = 1L)
        assertNotNull(entryB)
        assertTrue(storeB.endTask(entryB!!))

        // 损坏日志文件触发 CORRUPT 状态拒绝，并在确认后自愈
        journalFile.writeText("{not valid journal json")
        val storeC = GuiTaskJournalStore(journalFile, processInstance = UUID.randomUUID().toString())
        assertEquals(GuiTaskJournal.STORAGE_MESSAGE, storeC.checkRefusal())
        val corruptStatus = storeC.status()
        assertEquals(GuiTaskJournal.State.CORRUPT, corruptStatus.state)
        assertNotNull(corruptStatus.batchToken)
        assertTrue(storeC.acknowledge(corruptStatus.batchToken!!))
        assertNull(storeC.checkRefusal())
        assertFalse(storeC.status().batchToken != null)
    }
}
