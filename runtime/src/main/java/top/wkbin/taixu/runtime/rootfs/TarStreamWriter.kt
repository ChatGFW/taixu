package top.wkbin.taixu.runtime.rootfs

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * 纯 Kotlin POSIX `ustar` + PAX 扩展头（`x`）流式 TAR 归档写入器，与 [TarStreamExtractor] 100% 互通。
 *
 * - 支持普通文件、目录、符号链接（`Files.readSymbolicLink`）；
 * - 自动过滤虚拟挂载噪点（`proc/`、`sys/`、`dev/`、`tmp/`、`run/`、`*.sock`）；
 * - 对超过 100 字节的路径或链接目标自动写入 PAX `path` / `linkpath` 记录；
 * - 写入虚拟字节条目（如 `.taixu-snapshot/manifest.json`）供快速元信息预读。
 */
internal class TarStreamWriter(
    private val output: OutputStream,
) : Closeable {
    var writtenEntries: Int = 0
        private set

    fun writeBytesEntry(
        entryName: String,
        bytes: ByteArray,
        mode: Int = DEFAULT_FILE_MODE,
        mtimeSeconds: Long = System.currentTimeMillis() / 1000L,
    ) {
        val cleanName = normalizeEntryPath(entryName, isDir = false)
        writeHeaderWithPaxIfNeeded(cleanName, null, mode, bytes.size.toLong(), mtimeSeconds, TYPE_FILE)
        if (bytes.isNotEmpty()) {
            output.write(bytes)
            writePadding(bytes.size.toLong())
        }
        writtenEntries++
    }

    fun writeDirectoryTree(
        rootDir: File,
        archivePrefix: String = "",
        excludeTopDirs: Set<String> = DEFAULT_EXCLUDED_TOP_DIRS,
    ) {
        if (!rootDir.isDirectory) return
        val normalizedPrefix = archivePrefix.trim('/')
        if (normalizedPrefix.isNotEmpty()) {
            writeDirectoryEntry("$normalizedPrefix/", DEFAULT_DIR_MODE, rootDir.lastModified() / 1000L)
        }
        walkDirectory(rootDir, "", normalizedPrefix, excludeTopDirs)
    }

    private fun walkDirectory(
        dir: File,
        relDir: String,
        archivePrefix: String,
        excludeTopDirs: Set<String>,
    ) {
        val children = dir.listFiles()?.sortedBy { it.name } ?: return
        val buffer = ByteArray(IO_BUFFER_BYTES)
        for (child in children) {
            val childRel = if (relDir.isEmpty()) child.name else "$relDir/${child.name}"
            if (relDir.isEmpty() && child.name in excludeTopDirs) continue
            if (child.name.endsWith(".sock", ignoreCase = true)) continue
            val archivePath = if (archivePrefix.isEmpty()) childRel else "$archivePrefix/$childRel"
            val pathObj = child.toPath()
            val mtime = runCatching {
                Files.getLastModifiedTime(pathObj, LinkOption.NOFOLLOW_LINKS).toMillis() / 1000L
            }.getOrDefault(0L)

            if (Files.isSymbolicLink(pathObj)) {
                val linkTarget = runCatching {
                    Files.readSymbolicLink(pathObj).toString().replace('\\', '/')
                }.getOrNull() ?: continue
                writeSymlinkEntry(archivePath, linkTarget, mtime)
                continue
            }

            if (Files.isDirectory(pathObj, LinkOption.NOFOLLOW_LINKS)) {
                val mode = if (child.canExecute()) DEFAULT_DIR_MODE else 0x1ED
                writeDirectoryEntry("$archivePath/", mode, mtime)
                walkDirectory(child, childRel, archivePrefix, excludeTopDirs)
                continue
            }

            if (Files.isRegularFile(pathObj, LinkOption.NOFOLLOW_LINKS)) {
                val mode = if (child.canExecute()) EXECUTABLE_FILE_MODE else DEFAULT_FILE_MODE
                val size = child.length()
                writeHeaderWithPaxIfNeeded(archivePath, null, mode, size, mtime, TYPE_FILE)
                if (size > 0L) {
                    var written = 0L
                    FileInputStream(child).use { input ->
                        while (written < size) {
                            val maxRead = minOf(buffer.size.toLong(), size - written).toInt()
                            val n = input.read(buffer, 0, maxRead)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            written += n
                        }
                    }
                    while (written < size) {
                        output.write(0)
                        written++
                    }
                    writePadding(size)
                }
                writtenEntries++
            }
        }
    }

    private fun writeDirectoryEntry(name: String, mode: Int, mtimeSeconds: Long) {
        val clean = normalizeEntryPath(name, isDir = true)
        writeHeaderWithPaxIfNeeded(clean, null, mode and 0xFFF, 0L, mtimeSeconds, TYPE_DIR)
        writtenEntries++
    }

    private fun writeSymlinkEntry(name: String, linkTarget: String, mtimeSeconds: Long) {
        val clean = normalizeEntryPath(name, isDir = false)
        writeHeaderWithPaxIfNeeded(clean, linkTarget, SYMLINK_MODE, 0L, mtimeSeconds, TYPE_SYMLINK)
        writtenEntries++
    }

    private fun writeHeaderWithPaxIfNeeded(
        name: String,
        linkTarget: String?,
        mode: Int,
        size: Long,
        mtimeSeconds: Long,
        typeFlag: Byte,
    ) {
        val paxAttrs = linkedMapOf<String, String>()
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        if (nameBytes.size > MAX_NAME_BYTES || nameBytes.size != name.length) {
            paxAttrs["path"] = name
        }
        val linkBytes = linkTarget?.toByteArray(StandardCharsets.UTF_8)
        if (linkTarget != null && linkBytes != null && (linkBytes.size > MAX_LINK_BYTES || linkBytes.size != linkTarget.length)) {
            paxAttrs["linkpath"] = linkTarget
        }
        if (paxAttrs.isNotEmpty()) {
            val paxPayload = buildPaxPayload(paxAttrs)
            val paxName = "PaxHeaders.0/${name.takeLast(60)}"
            writeRawHeader(
                name = paxName.toByteArray(StandardCharsets.US_ASCII).take(MAX_NAME_BYTES).toByteArray(),
                mode = DEFAULT_FILE_MODE,
                size = paxPayload.size.toLong(),
                mtimeSeconds = mtimeSeconds,
                typeFlag = TYPE_PAX,
                linkName = ByteArray(0),
            )
            output.write(paxPayload)
            writePadding(paxPayload.size.toLong())
        }

        val headerName = if (nameBytes.size <= MAX_NAME_BYTES) nameBytes else nameBytes.copyOfRange(0, MAX_NAME_BYTES)
        val headerLink = when {
            linkBytes == null -> ByteArray(0)
            linkBytes.size <= MAX_LINK_BYTES -> linkBytes
            else -> linkBytes.copyOfRange(0, MAX_LINK_BYTES)
        }
        writeRawHeader(headerName, mode, size, mtimeSeconds, typeFlag, headerLink)
    }

    private fun writeRawHeader(
        name: ByteArray,
        mode: Int,
        size: Long,
        mtimeSeconds: Long,
        typeFlag: Byte,
        linkName: ByteArray,
    ) {
        val header = ByteArray(BLOCK_SIZE)
        name.copyInto(header, destinationOffset = 0, endIndex = minOf(name.size, MAX_NAME_BYTES))
        writeOctal(header, offset = 100, length = 8, value = mode.toLong() and 0xFFF)
        writeOctal(header, offset = 108, length = 8, value = 0L)
        writeOctal(header, offset = 116, length = 8, value = 0L)
        writeOctal(header, offset = 124, length = 12, value = size)
        writeOctal(header, offset = 136, length = 12, value = mtimeSeconds.coerceAtLeast(0L))
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = typeFlag
        linkName.copyInto(header, destinationOffset = 157, endIndex = minOf(linkName.size, MAX_LINK_BYTES))
        "ustar\u0000".toByteArray(StandardCharsets.US_ASCII).copyInto(header, destinationOffset = 257)
        "00".toByteArray(StandardCharsets.US_ASCII).copyInto(header, destinationOffset = 263)

        var sum = 0
        for (b in header) sum += b.toInt() and 0xFF
        writeOctal(header, offset = 148, length = 7, value = sum.toLong())
        header[155] = 0
        output.write(header)
    }

    private fun buildPaxPayload(attrs: Map<String, String>): ByteArray {
        val sb = StringBuilder()
        for ((k, v) in attrs) {
            val body = " $k=$v\n"
            var totalLen = body.length + 1
            while (true) {
                val candidate = "$totalLen$body"
                val utf8Len = candidate.toByteArray(StandardCharsets.UTF_8).size
                if (utf8Len == totalLen) {
                    sb.append(candidate)
                    break
                }
                totalLen = utf8Len
            }
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun writeOctal(dst: ByteArray, offset: Int, length: Int, value: Long) {
        val digits = java.lang.Long.toOctalString(value.coerceAtLeast(0L))
        val slots = length - 1
        val padded = if (digits.length >= slots) digits.takeLast(slots) else digits.padStart(slots, '0')
        padded.toByteArray(StandardCharsets.US_ASCII).copyInto(dst, destinationOffset = offset)
        dst[offset + slots] = 0
    }

    private fun writePadding(size: Long) {
        val rem = (size % BLOCK_SIZE).toInt()
        if (rem != 0) output.write(ByteArray(BLOCK_SIZE - rem))
    }

    private fun normalizeEntryPath(raw: String, isDir: Boolean): String {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        return if (isDir && !trimmed.endsWith('/')) "$trimmed/" else trimmed
    }

    override fun close() {
        output.write(ByteArray(BLOCK_SIZE * 2))
        output.flush()
    }

    companion object {
        private const val BLOCK_SIZE = 512
        private const val MAX_NAME_BYTES = 100
        private const val MAX_LINK_BYTES = 100
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val DEFAULT_FILE_MODE = 420 // 0644
        private const val EXECUTABLE_FILE_MODE = 493 // 0755
        private const val DEFAULT_DIR_MODE = 493 // 0755
        private const val SYMLINK_MODE = 511 // 0777
        private const val TYPE_FILE = '0'.code.toByte()
        private const val TYPE_SYMLINK = '2'.code.toByte()
        private const val TYPE_DIR = '5'.code.toByte()
        private const val TYPE_PAX = 'x'.code.toByte()
        val DEFAULT_EXCLUDED_TOP_DIRS = setOf("proc", "sys", "dev", "tmp", "run")
    }
}
