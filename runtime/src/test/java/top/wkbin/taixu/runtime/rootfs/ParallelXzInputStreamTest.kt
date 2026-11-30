package top.wkbin.taixu.runtime.rootfs

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class ParallelXzInputStreamTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun decodesMultiBlockXzIdenticallyToOriginalBytes() {
        val archive = File(tempFolder.root, "multi-block.xz")
        val blockA = ByteArray(128 * 1024) { ((it * 31) and 0xff).toByte() }
        val blockB = ByteArray(96 * 1024) { ((it * 17 + 7) and 0xff).toByte() }
        val blockC = ByteArray(64 * 1024) { ((it * 13 + 3) and 0xff).toByte() }
        val expected = blockA + blockB + blockC

        XZOutputStream(archive.outputStream().buffered(), LZMA2Options(1)).use { xz ->
            xz.write(blockA)
            xz.endBlock()
            xz.write(blockB)
            xz.endBlock()
            xz.write(blockC)
            xz.finish()
        }

        val actual = ParallelXzInputStream.open(archive).use { it.readBytes() }
        assertArrayEquals(expected, actual)
    }

    @Test
    fun fallsBackToSequentialForSingleBlockXz() {
        val archive = File(tempFolder.root, "single-block.xz")
        val expected = "taixu-single-block-rootfs-payload".repeat(200).toByteArray()

        XZOutputStream(archive.outputStream().buffered(), LZMA2Options(1)).use { xz ->
            xz.write(expected)
            xz.finish()
        }

        val actual = ParallelXzInputStream.open(archive).use { it.readBytes() }
        assertArrayEquals(expected, actual)
    }
}
