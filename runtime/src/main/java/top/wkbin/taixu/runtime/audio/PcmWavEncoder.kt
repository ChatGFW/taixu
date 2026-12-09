package top.wkbin.taixu.runtime.audio

import java.io.ByteArrayOutputStream

/** 纯 Kotlin PCM 16-bit Mono -> RIFF/WAVE 编码器，零第三方音频库依赖。 */
object PcmWavEncoder {
    private const val HEADER_SIZE = 44
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16

    fun encodeMono16Bit(samples: ShortArray, sampleRateHz: Int = 16_000): ByteArray {
        val safeRate = sampleRateHz.coerceAtLeast(8_000)
        val dataBytes = samples.size * 2
        val byteRate = safeRate * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS * (BITS_PER_SAMPLE / 8)
        val riffChunkSize = 36 + dataBytes

        val out = ByteArrayOutputStream(HEADER_SIZE + dataBytes)
        // RIFF header
        out.write('R'.code); out.write('I'.code); out.write('F'.code); out.write('F'.code)
        writeIntLe(out, riffChunkSize)
        out.write('W'.code); out.write('A'.code); out.write('V'.code); out.write('E'.code)
        // fmt sub-chunk
        out.write('f'.code); out.write('m'.code); out.write('t'.code); out.write(' '.code)
        writeIntLe(out, 16)
        writeShortLe(out, 1) // PCM format
        writeShortLe(out, CHANNELS)
        writeIntLe(out, safeRate)
        writeIntLe(out, byteRate)
        writeShortLe(out, blockAlign)
        writeShortLe(out, BITS_PER_SAMPLE)
        // data sub-chunk
        out.write('d'.code); out.write('a'.code); out.write('t'.code); out.write('a'.code)
        writeIntLe(out, dataBytes)

        for (sample in samples) {
            val s = sample.toInt()
            out.write(s and 0xFF)
            out.write((s shr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    private fun writeIntLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun writeShortLe(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }
}
