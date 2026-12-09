package top.wkbin.taixu.runtime.rootfs

import com.github.luben.zstd.ZstdInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.tukaani.xz.SeekableInputStream
import org.tukaani.xz.XZInputStream

/**
 * RootFS 归档流探测、零拷贝并行解压与流式完整性校验。
 *
 * 将文件导入与 APK 内置直读流（[AssetSeekableInputStream] + [ParallelXzInputStream]）
 * 收敛到同一魔数嗅探与校验规则中，避免把上百 MB 归档二次复制到 `cacheDir`。
 */
internal object RootfsArchiveStreams {
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    fun openArchiveStream(archive: File): InputStream {
        val magic = ByteArray(4)
        val count = BufferedInputStream(archive.inputStream()).use { it.read(magic) }
        rejectZipArchive(magic, count)
        return when {
            isGzip(magic, count) -> GZIPInputStream(archive.inputStream().buffered())
            isZstd(magic, count) -> ZstdInputStream(archive.inputStream().buffered())
            isXz(magic, count) -> ParallelXzInputStream.open(archive)
            else -> archive.inputStream().buffered()
        }
    }

    fun openDirectArchiveStream(
        archiveName: String,
        openSequential: () -> InputStream,
        openSeekable: (() -> SeekableInputStream)?,
    ): InputStream {
        val magic = ByteArray(4)
        val count = openSequential().use { it.read(magic) }
        rejectZipArchive(magic, count)
        return when {
            isGzip(magic, count) -> GZIPInputStream(openSequential().buffered())
            isZstd(magic, count) -> ZstdInputStream(openSequential().buffered())
            isXz(magic, count) -> if (openSeekable != null) {
                ParallelXzInputStream.open(
                    openSeekable = openSeekable,
                    openSequential = { openSequential().buffered() },
                )
            } else {
                XZInputStream(openSequential().buffered())
            }
            archiveName.endsWith(".xz", ignoreCase = true) -> XZInputStream(openSequential().buffered())
            else -> openSequential().buffered()
        }
    }

    fun verifyStreamSha256(
        openStream: () -> InputStream,
        expectedBytes: Long,
        expectedSha256: String,
    ): Boolean {
        val normalizedExpected = expectedSha256.trim().lowercase()
        if (expectedBytes <= 0L || normalizedExpected.length != 64) return false
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        openStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                totalBytes += read
            }
        }
        if (totalBytes != expectedBytes) return false
        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
        return actualHex == normalizedExpected
    }

    private fun rejectZipArchive(magic: ByteArray, count: Int) {
        if (count >= 2 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
            throw IllegalArgumentException(
                "ZIP 无法可靠保留 Linux 权限与符号链接，请使用 tar、tar.gz、tar.xz 或 tar.zst",
            )
        }
    }

    private fun isGzip(magic: ByteArray, count: Int): Boolean =
        count >= 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()

    private fun isZstd(magic: ByteArray, count: Int): Boolean =
        count >= 2 && magic[0] == 0x28.toByte() && magic[1] == 0xb5.toByte()

    private fun isXz(magic: ByteArray, count: Int): Boolean =
        count >= 2 && magic[0] == 0xfd.toByte() && magic[1] == 0x37.toByte()
}
