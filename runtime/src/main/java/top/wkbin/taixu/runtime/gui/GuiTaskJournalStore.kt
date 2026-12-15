package top.wkbin.taixu.runtime.gui

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 基于 `fsync` + 原子替换的文件持久化 [GuiTaskJournal] 适配层。
 *
 * 将跨进程崩溃中断检测与确认锁落盘到应用私有目录，使所有手机操控任务具备一致的抗中断保护。
 */
class GuiTaskJournalStore(
    private val journalFile: File,
    processInstance: String = UUID.randomUUID().toString(),
    clock: () -> Long = System::currentTimeMillis,
) {
    val journal: GuiTaskJournal = GuiTaskJournal(
        read = ::readFile,
        commit = ::writeAtomic,
        processInstance = processInstance,
        clock = clock,
    )

    fun checkRefusal(): String? = journal.refusal()

    fun interruptionNotice(): String? = journal.interruptionNotice()

    fun beginTask(
        taskId: Long,
        lifecycle: Long = 1L,
        tool: String? = null,
        action: String? = null,
    ): GuiTaskJournal.Entry? {
        val entry = journal.createEntry(taskId = taskId, lifecycle = lifecycle, tool = tool, action = action)
        return if (journal.mark(entry)) entry else null
    }

    fun endTask(entry: GuiTaskJournal.Entry): Boolean = journal.clear(entry)

    fun status(): GuiTaskJournal.Status = journal.status()

    fun acknowledge(token: String): Boolean = journal.acknowledge(token)

    fun retryStorage(): Boolean = journal.retryStorage()

    private fun readFile(): String? =
        if (!journalFile.exists()) null else journalFile.readText(Charsets.UTF_8)

    private fun writeAtomic(payload: String): Boolean {
        val parent = journalFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false
        val tmp = File(parent, "${journalFile.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(payload.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        return try {
            Files.move(
                tmp.toPath(),
                journalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), journalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: UnsupportedOperationException) {
            Files.move(tmp.toPath(), journalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }
    }
}
