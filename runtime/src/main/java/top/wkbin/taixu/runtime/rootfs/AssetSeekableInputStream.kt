package top.wkbin.taixu.runtime.rootfs

import android.content.res.AssetFileDescriptor
import android.system.ErrnoException
import android.system.Os
import java.io.IOException
import org.tukaani.xz.SeekableInputStream

/**
 * 面向未压缩 APK 内置资产的独立文件定位输入流（净室移植自 dsh-Go `AssetSeekableInputStream`）。
 *
 * 使用 `Os.pread(...)` 按相对资产起始偏移的独立游标读取，不修改共享资产描述符的文件偏移，
 * 使 [ParallelXzInputStream] 得以对内置 APK RootFS 归档做双线程并发块解码。
 */
class AssetSeekableInputStream(
    private val asset: AssetFileDescriptor,
) : SeekableInputStream() {
    private var offset = 0L

    override fun length(): Long = asset.length

    override fun position(): Long = offset

    override fun seek(pos: Long) {
        if (pos < 0L) throw IOException("Negative seek offset: $pos")
        offset = pos
    }

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (offset >= asset.length) return -1
        val count = minOf(len.toLong(), asset.length - offset).toInt()
        val read = try {
            Os.pread(asset.fileDescriptor, b, off, count, asset.startOffset + offset)
        } catch (e: ErrnoException) {
            throw IOException("Cannot read asset at offset=$offset", e)
        }
        if (read <= 0) return -1
        offset += read
        return read
    }

    override fun close() = asset.close()
}
