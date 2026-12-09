package top.wkbin.taixu.runtime.rootfs

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.tukaani.xz.BasicArrayCache
import org.tukaani.xz.MemoryLimitException
import org.tukaani.xz.SeekableFileInputStream
import org.tukaani.xz.SeekableInputStream
import org.tukaani.xz.SeekableXZInputStream
import org.tukaani.xz.XZInputStream

/**
 * 面向多 Block `.tar.xz` RootFS 归档的双线程预解码流。
 *
 * 使用两个独立的 [SeekableXZInputStream] 轮流提前解码下一 Block，
 * 让顺序消费 tar 流的解压线程与 LZMA2 解码并行；当归档只有单 Block、
 * 单 Block 解压后体积超过上限或触发内存限制时，自动回退顺序 [XZInputStream]。
 */
class ParallelXzInputStream private constructor(
    private val decoders: Array<SeekableXZInputStream>,
    private val blockSizes: IntArray,
) : InputStream() {

    private val workers = Array(2) { idx ->
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "taixu-xz-$idx").apply { isDaemon = true }
        }
    }
    private val pending = ArrayDeque<Future<ByteArray>>()
    private var nextBlock = 0
    private var current: ByteArray? = null
    private var recycled: ByteArray? = null
    private var offset = 0

    @Volatile
    private var closed = false

    init {
        submitNext()
        submitNext()
    }

    private fun submitNext() {
        if (nextBlock >= blockSizes.size) return
        val blockIndex = nextBlock++
        val reusable = recycled
        recycled = null
        pending.addLast(
            workers[blockIndex % 2].submit<ByteArray> {
                val decoder = decoders[blockIndex % 2]
                decoder.seekToBlock(blockIndex)
                val targetSize = blockSizes[blockIndex]
                val buffer = if (reusable != null && reusable.size == targetSize) {
                    reusable
                } else {
                    ByteArray(targetSize)
                }
                var filled = 0
                while (filled < targetSize) {
                    if (closed) throw InterruptedIOException("xz decoding cancelled")
                    val read = decoder.read(buffer, filled, minOf(CHUNK_BYTES, targetSize - filled))
                    if (read < 0) throw IOException("truncated xz block #$blockIndex")
                    filled += read
                }
                buffer
            },
        )
    }

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("xz stream closed")
        if (len == 0) return 0
        try {
            if (current == null) {
                if (pending.size < 2) submitNext()
                if (pending.isEmpty()) return -1
                current = pending.removeFirst().get()
                offset = 0
            }
            val block = current!!
            val count = minOf(len, block.size - offset)
            block.copyInto(b, off, offset, offset + count)
            offset += count
            if (offset == block.size) {
                current = null
                if (nextBlock < blockSizes.size && blockSizes[nextBlock] == block.size) {
                    recycled = block
                }
            }
            return count
        } catch (err: Throwable) {
            val root = (err as? ExecutionException)?.cause ?: err
            runCatching { close() }.onFailure { root.addSuppressed(it) }
            throw root
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        recycled = null
        workers.forEach { it.shutdownNow() }
        workers.forEach { it.awaitTermination(1, TimeUnit.MINUTES) }
        try {
            decoders[0].close()
        } finally {
            decoders[1].close()
        }
    }

    companion object {
        private const val CHUNK_BYTES = 64 * 1024
        private const val MAX_BLOCK_BYTES = 24L * 1024 * 1024
        private const val DECODER_MEMORY_LIMIT_KIB = 32 * 1024

        /**
         * 打开指定 `.xz` 文件流；满足多 Block 且在内存预算内时返回双线程预解码流，
         * 否则自动降级到标准顺序 [XZInputStream]。
         */
        fun open(file: File): InputStream =
            open(
                openSeekable = { SeekableFileInputStream(file) },
                openSequential = { file.inputStream().buffered() },
            )

        /** 面向自定义可定位流（如 [AssetSeekableInputStream]）的通用并行 XZ 打开入口。 */
        fun open(
            openSeekable: () -> SeekableInputStream,
            openSequential: () -> InputStream,
        ): InputStream {
            var first: SeekableXZInputStream? = null
            var second: SeekableXZInputStream? = null
            val cache = BasicArrayCache()
            try {
                first = openSeekable(openSeekable, cache)
                val count = first.blockCount
                if (count < 2 || (0 until count).any { first.getBlockSize(it) !in 1..MAX_BLOCK_BYTES }) {
                    first.close()
                    return XZInputStream(openSequential())
                }
                val sizes = IntArray(count) { first.getBlockSize(it).toInt() }
                // 预读每个 Block 首字节，校验所有 Block 字典内存均不超限
                repeat(count) { idx ->
                    first.seekToBlock(idx)
                    first.read()
                }
                second = openSeekable(openSeekable, cache)
                return ParallelXzInputStream(arrayOf(first, second), sizes)
            } catch (_: MemoryLimitException) {
                runCatching { first?.close() }
                runCatching { second?.close() }
                return XZInputStream(openSequential())
            } catch (err: Throwable) {
                runCatching { first?.close() }.onFailure { err.addSuppressed(it) }
                runCatching { second?.close() }.onFailure { err.addSuppressed(it) }
                throw err
            }
        }

        private fun openSeekable(
            openStream: () -> SeekableInputStream,
            cache: BasicArrayCache,
        ): SeekableXZInputStream {
            val raw = openStream()
            return try {
                SeekableXZInputStream(raw, DECODER_MEMORY_LIMIT_KIB, true, cache)
            } catch (err: Throwable) {
                runCatching { raw.close() }.onFailure { err.addSuppressed(it) }
                throw err
            }
        }
    }
}
