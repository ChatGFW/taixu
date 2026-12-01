package top.wkbin.taixu.core.common.files

/**
 * 多文件批量选取与流式拷贝预算器（参考 dsh-Go SelectedFileBudget 设计）：
 * - 独立约束单批最大文件数、单文件上限与多文件累计总字节上限；
 * - 不完全信任外部 ContentProvider 汇报的 `OpenableColumns.SIZE`（允许为 0/null 或偏小），
 *   通过 [maxBytesForNext] 将剩余累计预算下推给 [BoundedStreamCopy]，在真实流读取阶段物理兜底。
 */
class AttachmentSelectionBudget(
    val maxFiles: Int = DEFAULT_MAX_FILES,
    val maxFileBytes: Long = BoundedStreamCopy.DEFAULT_MAX_ATTACHMENT_BYTES,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    private val copiedPerHandle = mutableMapOf<String, Long>()
    var totalCopiedBytes: Long = 0L
        private set

    init {
        require(maxFiles in 1..MAX_SUPPORTED_FILES) { "maxFiles out of bounds: $maxFiles" }
        require(maxFileBytes > 0L && maxTotalBytes >= maxFileBytes) {
            "Invalid attachment budget bounds: maxFileBytes=$maxFileBytes, maxTotalBytes=$maxTotalBytes"
        }
    }

    enum class MetadataRejectReason {
        EMPTY,
        TOO_MANY_FILES,
        FILE_TOO_LARGE,
        TOTAL_TOO_LARGE,
    }

    /** 基于 cursor 声明大小做批前预检（null/0 视为未知，放行到流式拷贝兜底）。 */
    fun validateDeclaredSizes(declaredSizes: List<Long?>): MetadataRejectReason? {
        if (declaredSizes.isEmpty()) return MetadataRejectReason.EMPTY
        if (declaredSizes.size > maxFiles) return MetadataRejectReason.TOO_MANY_FILES
        val known = declaredSizes.filterNotNull()
        if (known.any { it < 0L || it > maxFileBytes }) return MetadataRejectReason.FILE_TOO_LARGE
        if (known.sum() > maxTotalBytes) return MetadataRejectReason.TOTAL_TOO_LARGE
        return null
    }

    /** 为下一份文件计算本次流拷贝允许的最大字节数（同时受单文件上限与全批剩余额度制约）。 */
    fun maxBytesForNext(handle: String): Long {
        val usedByHandle = copiedPerHandle[handle] ?: 0L
        return minOf(maxFileBytes - usedByHandle, maxTotalBytes - totalCopiedBytes).coerceAtLeast(0L)
    }

    /** 记录实际写入字节数；超出单文件或累计上限时抛出异常并保持预算状态不被污染。 */
    fun recordAccepted(handle: String, bytes: Long) {
        require(bytes >= 0L) { "Negative bytes: $bytes" }
        val nextForHandle = (copiedPerHandle[handle] ?: 0L) + bytes
        require(nextForHandle <= maxFileBytes && totalCopiedBytes + bytes <= maxTotalBytes) {
            "Attachment selection budget exceeded (bytes=$bytes, total=$totalCopiedBytes/$maxTotalBytes)"
        }
        copiedPerHandle[handle] = nextForHandle
        totalCopiedBytes += bytes
    }

    companion object {
        const val DEFAULT_MAX_FILES = 9
        const val MAX_SUPPORTED_FILES = 32
        const val DEFAULT_MAX_TOTAL_BYTES = 300L * 1024L * 1024L

        fun formatCountOverflowNotice(totalPicked: Int, maxFiles: Int): String? {
            val skipped = totalPicked - maxFiles
            return if (skipped > 0) "单次最多添加 $maxFiles 个附件，已跳过超出数量上限的 $skipped 个文件" else null
        }
    }
}
