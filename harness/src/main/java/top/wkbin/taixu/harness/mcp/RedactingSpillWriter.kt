package top.wkbin.taixu.harness.mcp

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import top.wkbin.taixu.core.common.files.BoundedStreamCopy
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.effects.safeTake

/**
 * MCP 超大响应流式落盘脱敏写入器：
 * - 以固定滑动窗口流式缓冲文本，优先在换行或 JSON 分隔符处切分后再执行 [SecretRedactor] 脱敏，
 *   兼顾移动端低堆内存（无需拼装整块 4MB 字符串）与跨分块凭证不漏脱敏（见 SECURITY_SURFACE.md）。
 * - 支持增量 UTF-8 字节解码（处理跨越 `read()` / 单字节 `probe` 边界的多字节字符）。
 */
internal class RedactingSpillWriter(
    private val file: File,
    secretValues: Collection<String> = emptyList(),
) {
    private val out = FileOutputStream(file)
    private val redactor = SecretRedactor()
    private val secrets = secretValues.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
    private val overlap = maxOf(DEFAULT_OVERLAP_CHARS, (secrets.firstOrNull()?.length ?: 0) + 64)
        .coerceAtMost(MAX_OVERLAP_CHARS)
    private val buffer = StringBuilder()
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val byteBuf = ByteBuffer.allocate(BoundedStreamCopy.DEFAULT_BUFFER_SIZE + 16)
    private val charBuf = CharBuffer.allocate(BoundedStreamCopy.DEFAULT_BUFFER_SIZE + 16)

    fun appendBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        var cursor = offset
        var remaining = length
        while (remaining > 0) {
            val step = minOf(remaining, byteBuf.remaining())
            byteBuf.put(bytes, cursor, step)
            cursor += step
            remaining -= step
            drainDecoder(endOfInput = false)
        }
    }

    fun append(text: CharSequence, start: Int = 0, end: Int = text.length) {
        if (end <= start) return
        buffer.append(text, start, end)
        flushReady()
    }

    fun finish() {
        drainDecoder(endOfInput = true)
        charBuf.clear()
        decoder.flush(charBuf)
        charBuf.flip()
        if (charBuf.hasRemaining()) buffer.append(charBuf)
        if (buffer.isNotEmpty()) {
            val tail = buffer.toString()
            buffer.clear()
            writeRedacted(tail)
        }
        out.close()
    }

    fun abort() {
        buffer.clear()
        runCatching { out.close() }
        runCatching { file.delete() }
    }

    private fun drainDecoder(endOfInput: Boolean) {
        byteBuf.flip()
        while (true) {
            charBuf.clear()
            val result = decoder.decode(byteBuf, charBuf, endOfInput)
            charBuf.flip()
            if (charBuf.hasRemaining()) {
                buffer.append(charBuf)
                flushReady()
            }
            if (!result.isOverflow) break
        }
        byteBuf.compact()
    }

    private fun flushReady() {
        while (buffer.length >= FLUSH_THRESHOLD_CHARS + overlap) {
            if (hasUnclosedPemBlock() && buffer.length < MAX_PEM_HOLD_CHARS) return
            val cut = chooseSplitIndex(buffer.length - overlap)
            if (cut <= 0) return
            val chunk = buffer.substring(0, cut)
            buffer.delete(0, cut)
            writeRedacted(chunk)
        }
    }

    private fun hasUnclosedPemBlock(): Boolean {
        val begin = buffer.lastIndexOf("-----BEGIN ")
        if (begin < 0) return false
        return buffer.indexOf("-----END ", begin) < 0
    }

    private fun chooseSplitIndex(maxCut: Int): Int {
        val minCut = (maxCut / 2).coerceAtLeast(1)
        for (i in maxCut - 1 downTo minCut) {
            if (buffer[i] == '\n') return i + 1
        }
        for (i in maxCut - 1 downTo minCut) {
            val ch = buffer[i]
            if (ch == ',' || ch == '}' || ch == ']' || ch == ';') return i + 1
        }
        for (i in maxCut - 1 downTo minCut) {
            val ch = buffer[i]
            if ((ch == ' ' || ch == '\t') && isSafeWhitespaceCut(i)) return i + 1
        }
        return maxCut
    }

    private fun isSafeWhitespaceCut(index: Int): Boolean {
        val lookback = buffer.substring((index - 48).coerceAtLeast(0), index)
        return ':' !in lookback && '=' !in lookback && "--" !in lookback &&
            !lookback.contains("Bearer", ignoreCase = true) && !lookback.contains("Basic", ignoreCase = true)
    }

    private fun writeRedacted(segment: String) {
        val redacted = redact(segment, redactor, secrets)
        out.write(redacted.toByteArray(Charsets.UTF_8))
    }

    companion object {
        private const val FLUSH_THRESHOLD_CHARS = 32 * 1024
        private const val DEFAULT_OVERLAP_CHARS = 8 * 1024
        private const val MAX_OVERLAP_CHARS = 32 * 1024
        private const val MAX_PEM_HOLD_CHARS = 64 * 1024

        fun redactPreview(raw: String, maxChars: Int, secretValues: Collection<String> = emptyList()): String {
            val secrets = secretValues.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
            return redact(raw, SecretRedactor(), secrets).safeTake(maxChars)
        }

        private fun redact(raw: String, redactor: SecretRedactor, secrets: List<String>): String {
            var result = redactor.redact(raw)
            for (secret in secrets) {
                result = result.replace(secret, "[REDACTED]")
            }
            return result
        }
    }
}
