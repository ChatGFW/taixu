package top.wkbin.taixu.core.common.files

/**
 * 所选文件硬预算策略（独立于 ContentProvider 缺失或不准确的 SIZE 列，净室移植自 dsh-Go `SelectedFileBudget`）。
 *
 * - 外部导入场景严格约束文件数量与单文件/总字节上限；
 * - [chunkSize] 按当前剩余额度加 1 字节作为哨兵阈值，即使实际读取超出预期也能在溢出第一时间报错拦截；
 * - 宿主自身外观选择（`own = true`）放宽至单文件 [OWN_MAX]（30 MiB）。
 */
class SelectedFileBudget(
    val maxFiles: Int,
    val maxBytes: Int,
    val maxTotalBytes: Int,
    own: Boolean = false,
) {
    private val counts = mutableMapOf<String, Int>()
    private var total = 0

    init {
        if (own) {
            require(maxFiles == 1 && maxBytes in 1..OWN_MAX && maxTotalBytes in 1..OWN_MAX) {
                "invalid own selection budget"
            }
        } else {
            require(
                maxFiles in 1..EXTERNAL_MAX_FILES &&
                    maxBytes in 1..EXTERNAL_MAX_BYTES &&
                    maxTotalBytes in 1..EXTERNAL_MAX_TOTAL_BYTES,
            ) {
                "invalid external selection budget"
            }
        }
    }

    fun checkMetadata(sizes: List<Long?>) {
        require(sizes.size in 1..maxFiles) { "too-many-files" }
        require(sizes.all { it == null || it in 0..maxBytes.toLong() }) { "too-large" }
        require(sizes.filterNotNull().sum() <= maxTotalBytes.toLong()) { "too-large" }
    }

    /** 预留 1 字节哨兵，即使远端文件真实长度大于声明也能在临界读入时即时触发超限。 */
    fun chunkSize(handle: String): Int =
        minOf(
            READ_CHUNK_BYTES,
            maxBytes - (counts[handle] ?: 0) + 1,
            maxTotalBytes - total + 1,
        )

    fun accept(handle: String, bytes: Int) {
        val next = (counts[handle] ?: 0).toLong() + bytes
        require(bytes >= 0 && next <= maxBytes && total.toLong() + bytes <= maxTotalBytes) {
            "too-large"
        }
        counts[handle] = next.toInt()
        total += bytes
    }

    fun totalBytes(): Int = total

    fun fileBytes(handle: String): Int = counts[handle] ?: 0

    companion object {
        const val OWN_MAX = 30 * 1024 * 1024
        const val EXTERNAL_MAX_FILES = 4
        const val EXTERNAL_MAX_BYTES = 8 * 1024 * 1024
        const val EXTERNAL_MAX_TOTAL_BYTES = 16 * 1024 * 1024
        private const val READ_CHUNK_BYTES = 64 * 1024
    }
}
