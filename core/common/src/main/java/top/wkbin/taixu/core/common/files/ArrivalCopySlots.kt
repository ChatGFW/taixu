package top.wkbin.taixu.core.common.files

import java.io.File
import java.nio.file.Files

/**
 * 并发到达文件拷贝临时槽位守卫（净室移植自 dsh-Go LinkCopySlots）：
 * - 在统一监视锁内创建新槽位并按时间倒序清理超出 [keepCompleted] 的历史槽位；
 * - 正在执行外部 ContentProvider/网络拷贝的活跃槽位注册在 [activeSlots] 集合中，
 *   绝不会被另一并发到达任务的修剪逻辑误删。
 */
object ArrivalCopySlots {
    private const val DEFAULT_KEEP_COMPLETED = 6
    private val lock = Any()
    private val activeSlots = HashSet<File>()

    fun <T> withSlot(
        root: File,
        keepCompleted: Int = DEFAULT_KEEP_COMPLETED,
        prefix: String = "arrival-",
        action: (File) -> T,
    ): T {
        require(keepCompleted >= 0) { "keepCompleted must be >= 0" }
        val slot = synchronized(lock) {
            if (!root.isDirectory) root.mkdirs()
            val existing = root.listFiles()
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            for (candidate in existing.drop(keepCompleted)) {
                if (candidate !in activeSlots) {
                    candidate.deleteRecursively()
                }
            }
            Files.createTempDirectory(root.toPath(), prefix).toFile().also { created ->
                activeSlots += created
            }
        }
        return try {
            action(slot)
        } finally {
            synchronized(lock) {
                activeSlots -= slot
            }
        }
    }
}
