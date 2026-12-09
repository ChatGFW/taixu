package top.wkbin.taixu.runtime.rootfs

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.SeekableInputStream
import org.tukaani.xz.XZOutputStream

class ParallelXzSeekableOverloadTest {

    private class ByteArraySeekableInputStream(private val data: ByteArray) : SeekableInputStream() {
        private var pos = 0

        override fun length(): Long = data.size.toLong()
        override fun position(): Long = pos.toLong()
        override fun seek(p: Long) {
            if (p < 0L) throw IOException("Negative seek: $p")
            pos = p.toInt().coerceAtMost(data.size)
        }

        override fun read(): Int = if (pos >= data.size) -1 else data[pos++].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= data.size) return -1
            val count = minOf(len, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }

    @Test
    fun `open with custom seekable factory decodes multi-block and falls back for single-block`() {
        val partA = ByteArray(64 * 1024) { ((it * 19) and 0xff).toByte() }
        val partB = ByteArray(48 * 1024) { ((it * 23 + 5) and 0xff).toByte() }
        val expectedMulti = partA + partB

        val multiBytes = ByteArrayOutputStream().also { raw ->
            XZOutputStream(raw, LZMA2Options(1)).use { xz ->
                xz.write(partA)
                xz.endBlock()
                xz.write(partB)
                xz.finish()
            }
        }.toByteArray()

        var seqOpened = 0
        val decodedMulti = ParallelXzInputStream.open(
            openSeekable = { ByteArraySeekableInputStream(multiBytes) },
            openSequential = {
                seqOpened++
                ByteArrayInputStream(multiBytes)
            },
        ).use { it.readBytes() }
        assertArrayEquals(expectedMulti, decodedMulti)
        assertEquals(0, seqOpened)

        val expectedSingle = "single-block-asset-payload".repeat(120).toByteArray()
        val singleBytes = ByteArrayOutputStream().also { raw ->
            XZOutputStream(raw, LZMA2Options(1)).use { xz ->
                xz.write(expectedSingle)
                xz.finish()
            }
        }.toByteArray()

        val decodedSingle = ParallelXzInputStream.open(
            openSeekable = { ByteArraySeekableInputStream(singleBytes) },
            openSequential = {
                seqOpened++
                ByteArrayInputStream(singleBytes)
            },
        ).use { it.readBytes() }
        assertArrayEquals(expectedSingle, decodedSingle)
        assertEquals(1, seqOpened)
    }
}
