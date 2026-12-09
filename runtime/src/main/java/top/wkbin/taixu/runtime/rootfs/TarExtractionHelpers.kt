package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path

/**
 * 流式 Tar 解压的单次会话状态与稀疏零洞写入辅助（净室移植自 dsh-Go TarExtractor）：
 * - 对空目标目录启用 [cleanTarget] 快路径：`seenTargets` 与 `createdDirs` 记录已落盘路径，
 *   免除数万次无谓的 `deleteTree`、`ensurePathWritable` 爬父目录与 `Files.isSymbolicLink` 检查；
 * - 复用单个 64 KiB 读缓冲消除每文件分配开销；
 * - [verifiedParents] 缓存已核验未越界的规范目录（遇到新符号链接或 `.wh.` 清理时失效重建）；
 * - 对对齐的 4 KiB 全零页跳过物理写盘，直接前推 `FileChannel` 游标形成稀疏空洞，大幅降低镜像解包耗时与闪存写入放大。
 */
internal class TarExtractionSession(
    destination: File,
    handleWhiteouts: Boolean,
    private val makeWritable: (File) -> Unit,
) {
    val destPath: Path = destination.toPath().toAbsolutePath().normalize()
    val buffer = ByteArray(BUFFER_SIZE)
    val cleanTarget: Boolean = !handleWhiteouts && (destination.list()?.isEmpty() == true)

    private val verifiedParents = HashMap<String, Path>(256)
    private val createdDirs = HashSet<String>(256)
    private val seenTargets = HashSet<String>(4096)
    val deferredDirs = ArrayList<Pair<File, Int>>(256)

    fun invalidateDirCache() {
        verifiedParents.clear()
        createdDirs.clear()
    }

    /** 解析安全相对路径并缓存父目录校验，防止软链逃逸。 */
    fun resolveSafeTarget(cleanEntryName: String): Path? {
        if (cleanEntryName.isBlank()) return null
        val slash = cleanEntryName.lastIndexOf('/')
        val parentRel = if (slash > 0) cleanEntryName.substring(0, slash) else ""
        val leaf = if (slash >= 0) cleanEntryName.substring(slash + 1) else cleanEntryName
        if (leaf.isEmpty() || leaf == "." || leaf == "..") return null

        val parentPath = if (!cleanEntryName.contains("..") && !cleanEntryName.contains("/./") && !cleanEntryName.startsWith("./")) {
            verifiedParents[parentRel] ?: run {
                val candidateParent = if (parentRel.isEmpty()) destPath else destPath.resolve(parentRel).normalize()
                if (!candidateParent.startsWith(destPath)) return null
                verifiedParents[parentRel] = candidateParent
                candidateParent
            }
        } else {
            val candidate = destPath.resolve(cleanEntryName).normalize()
            if (!candidate.startsWith(destPath)) return null
            return candidate
        }
        val candidate = parentPath.resolve(leaf)
        return candidate.takeIf { it.startsWith(destPath) }
    }

    fun ensureParentDir(dir: File?) {
        if (dir == null) return
        val key = dir.path
        if (!createdDirs.add(key)) return
        makeWritable(dir.parentFile ?: dir)
        dir.mkdirs()
        if (!dir.canWrite()) dir.setWritable(true, true)
    }

    /** 干净目标目录初次出现的新路径无需前置删除检查，避免上万次 stat/lstat 系统调用。 */
    fun needsPreDelete(target: File): Boolean {
        if (!cleanTarget) return true
        return !seenTargets.add(target.path)
    }

    /** 按 4 KiB 对齐检测全零页，跳过物理零填充以稀疏洞写入磁盘。 */
    fun copySparseToFile(
        input: InputStream,
        out: FileOutputStream,
        size: Long,
        skipPadding: (InputStream, Long) -> Unit,
    ) {
        var remaining = size
        var channel: FileChannel? = null
        var trailingHole = false
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = readChunk(input, toRead)
            if (read <= 0) break

            var written = 0
            var offset = 0
            while (offset + PAGE_SIZE <= read) {
                if (isZeroPage(offset)) {
                    if (offset > written) {
                        out.write(buffer, written, offset - written)
                    }
                    val ch = channel ?: out.channel.also { channel = it }
                    ch.position(ch.position() + PAGE_SIZE)
                    written = offset + PAGE_SIZE
                    trailingHole = true
                }
                offset += PAGE_SIZE
            }
            if (read > written) {
                out.write(buffer, written, read - written)
                trailingHole = false
            }
            remaining -= read
        }
        if (trailingHole && size > 0L) {
            val ch = channel!!
            if (ch.size() < size) {
                ch.write(ByteBuffer.wrap(ByteArray(1)), size - 1L)
            }
        }
        skipPadding(input, size)
    }

    private fun readChunk(input: InputStream, maxBytes: Int): Int {
        var off = 0
        while (off < maxBytes) {
            val n = input.read(buffer, off, maxBytes - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun isZeroPage(from: Int): Boolean {
        for (i in from until from + PAGE_SIZE) {
            if (buffer[i].toInt() != 0) return false
        }
        return true
    }

    companion object {
        const val BUFFER_SIZE = 64 * 1024
        private const val PAGE_SIZE = 4096
    }
}
