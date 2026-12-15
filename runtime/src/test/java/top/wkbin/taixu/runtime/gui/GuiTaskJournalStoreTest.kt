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
        val entryA = storeA.beginTask(taskId = 42L, lifecycle = 1L, tool = "tap", action = "button")
        assertNotNull(entryA)
        assertTrue(journalFile.isFile)

        // 重启后新进程 B 只暴露可清除的中断提示，不再阻塞新任务
        val storeB = GuiTaskJournalStore(journalFile, processInstance = procB, clock = { 2_000L })
        assertNull(storeB.checkRefusal())
        assertNotNull(storeB.interruptionNotice())

        val status = storeB.status()
        assertEquals(GuiTaskJournal.State.READY, status.state)
        assertEquals(1, status.interruptedCount)
        assertEquals("tap", status.latestTool)
        assertNotNull(status.batchToken)

        // 新任务可直接运行，确认中断提示后清理遗留标记
        val entryB = storeB.beginTask(taskId = 44L, lifecycle = 1L)
        assertNotNull(entryB)
        assertTrue(storeB.endTask(entryB!!))
        assertTrue(storeB.acknowledge(status.batchToken!!))
        assertNull(storeB.interruptionNotice())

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
