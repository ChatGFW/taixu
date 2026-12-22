package top.wkbin.taixu.harness.diagnostics

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** OTLP v1 SpanKind 枚举值。 */
enum class OtlpSpanKind(val wireValue: Int) {
    UNSPECIFIED(0),
    INTERNAL(1),
    SERVER(2),
    CLIENT(3),
}

/** OTLP v1 属性值。 */
sealed interface OtlpAttrValue {
    data class Str(val value: String) : OtlpAttrValue
    data class IntVal(val value: Long) : OtlpAttrValue
    data class BoolVal(val value: Boolean) : OtlpAttrValue
    data class StrArray(val values: List<String>) : OtlpAttrValue
}

/** OTLP v1 Span Event。 */
data class OtlpSpanEvent(
    val name: String,
    val timeUnixNano: Long,
    val attributes: Map<String, OtlpAttrValue> = emptyMap(),
)

/** OTLP v1 Span 数据模型。 */
data class OtlpSpanData(
    val traceId: ByteArray,
    val spanId: ByteArray,
    val parentSpanId: ByteArray = ByteArray(0),
    val name: String,
    val kind: OtlpSpanKind = OtlpSpanKind.INTERNAL,
    val startTimeUnixNano: Long,
    val endTimeUnixNano: Long,
    val attributes: Map<String, OtlpAttrValue> = emptyMap(),
    val events: List<OtlpSpanEvent> = emptyList(),
    val statusCode: Int = 0,
    val statusMessage: String = "",
)

/** OTLP `ExportTraceServiceResponse.partial_success` 解析结果。 */
data class OtlpPartialSuccess(
    val rejectedSpans: Long = 0L,
    val errorMessage: String = "",
)

/**
 * 零依赖纯 Kotlin OTLP/HTTP Protobuf v1 编解码器：
 * 直接按 OpenTelemetry Trace v1 wire format 编码 `ExportTraceServiceRequest`
 * 并解码 `ExportTraceServiceResponse`，无需引入重型 protobuf 运行时。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object OtlpTraceEncoder {
    private const val WIRE_VARINT = 0
    private const val WIRE_FIXED64 = 1
    private const val WIRE_LENGTH_DELIMITED = 2

    fun encodeExportRequest(
        serviceName: String,
        scopeName: String,
        spans: List<OtlpSpanData>,
    ): ByteArray {
        val scope = ProtoWriter().apply {
            writeString(1, scopeName)
        }.toByteArray()

        val scopeSpans = ProtoWriter().apply {
            writeBytes(1, scope)
            spans.forEach { writeBytes(2, encodeSpan(it)) }
        }.toByteArray()

        val resource = ProtoWriter().apply {
            writeBytes(1, encodeKeyValue("service.name", OtlpAttrValue.Str(serviceName)))
        }.toByteArray()

        val resourceSpans = ProtoWriter().apply {
            writeBytes(1, resource)
            writeBytes(2, scopeSpans)
        }.toByteArray()

        return ProtoWriter().apply {
            writeBytes(1, resourceSpans)
        }.toByteArray()
    }

    /** 将指定会话的脱敏请求快照列表编码为标准 OTLP `.pb` 字节流。 */
    fun encodeFromSnapshots(
        sessionId: String,
        snapshots: List<RequestContextSnapshot>,
        serviceName: String = "TaiXu",
    ): ByteArray {
        val traceId = hashBytes("trace:$sessionId", 16)
        val rootSpanId = hashBytes("root:$sessionId", 8)
        val minStartMs = snapshots.minOfOrNull { it.capturedAt } ?: System.currentTimeMillis()
        val maxEndMs = snapshots.maxOfOrNull { it.capturedAt } ?: minStartMs
        val rootSpan = OtlpSpanData(
            traceId = traceId,
            spanId = rootSpanId,
            name = "invoke_agent $serviceName",
            kind = OtlpSpanKind.INTERNAL,
            startTimeUnixNano = TimeUnit.MILLISECONDS.toNanos(minStartMs),
            endTimeUnixNano = TimeUnit.MILLISECONDS.toNanos(maxOf(maxEndMs, minStartMs)),
            attributes = mapOf(
                "gen_ai.operation.name" to OtlpAttrValue.Str("invoke_agent"),
                "taixu.trace.format_version" to OtlpAttrValue.IntVal(1L),
                "taixu.snapshot_count" to OtlpAttrValue.IntVal(snapshots.size.toLong()),
            ),
        )
        val childSpans = snapshots.mapIndexed { idx, snap ->
            val tsNano = TimeUnit.MILLISECONDS.toNanos(snap.capturedAt)
            val attrs = buildMap<String, OtlpAttrValue> {
                put("gen_ai.operation.name", OtlpAttrValue.Str("chat"))
                put("taixu.protocol", OtlpAttrValue.Str(snap.protocol))
                put("taixu.round", OtlpAttrValue.IntVal(snap.round.toLong()))
                put("taixu.attempt", OtlpAttrValue.IntVal(snap.attempt.toLong()))
                put("taixu.request.bytes", OtlpAttrValue.IntVal(snap.bodyBytes))
                snap.firstChangedBlock?.let {
                    put("taixu.context.first_changed_block", OtlpAttrValue.Str(it))
                }
            }
            OtlpSpanData(
                traceId = traceId,
                spanId = hashBytes("span:$sessionId:$idx:${snap.operationId}:${snap.round}:${snap.attempt}", 8),
                parentSpanId = rootSpanId,
                name = "chat ${snap.protocol}",
                kind = OtlpSpanKind.CLIENT,
                startTimeUnixNano = tsNano,
                endTimeUnixNano = tsNano,
                attributes = attrs,
            )
        }
        return encodeExportRequest(
            serviceName = serviceName,
            scopeName = "taixu.harness",
            spans = listOf(rootSpan) + childSpans,
        )
    }

    /** 将 `trace.pb` 与各快照的脱敏分区文本打包为 ZIP 归档。 */
    fun writeZipArchive(
        output: OutputStream,
        tracePb: ByteArray,
        snapshots: List<RequestContextSnapshot>,
    ) {
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("trace.pb"))
            zip.write(tracePb)
            zip.closeEntry()
            snapshots.forEachIndexed { idx, snap ->
                val entryName = "requests/op-${idx + 1}-r${snap.round}-a${snap.attempt}.txt"
                zip.putNextEntry(ZipEntry(entryName))
                val content = buildString {
                    append("protocol: ").appendLine(snap.protocol)
                    append("bytes: ").appendLine(snap.bodyBytes)
                    snap.firstChangedBlock?.let {
                        append("first_changed_block: ").appendLine(it)
                    }
                    appendLine()
                    snap.sections.forEach { section ->
                        append(section.label).appendLine()
                        appendLine(section.preview)
                        if (section.previewTruncated) appendLine("[truncated]")
                        appendLine()
                    }
                }
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    /** 解析 `ExportTraceServiceResponse` 中的 `partial_success`（字段 1）。 */
    fun decodeExportResponse(bytes: ByteArray): OtlpPartialSuccess {
        var pos = 0
        var rejected = 0L
        var errorMessage = ""
        while (pos < bytes.size) {
            val (tag, afterTag) = readVarint(bytes, pos)
            pos = afterTag
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()
            if (fieldNumber == 1 && wireType == WIRE_LENGTH_DELIMITED) {
                val (bodyStart, bodyEnd) = readDelimitedRange(bytes, pos, "partial_success message")
                val parsed = decodePartialSuccess(bytes.copyOfRange(bodyStart, bodyEnd))
                rejected = parsed.rejectedSpans
                errorMessage = parsed.errorMessage
                pos = bodyEnd
            } else {
                pos = skipField(bytes, pos, wireType)
            }
        }
        return OtlpPartialSuccess(rejected, errorMessage)
    }

    private fun decodePartialSuccess(bytes: ByteArray): OtlpPartialSuccess {
        var pos = 0
        var rejected = 0L
        var message = ""
        while (pos < bytes.size) {
            val (tag, afterTag) = readVarint(bytes, pos)
            pos = afterTag
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()
            when {
                fieldNumber == 1 && wireType == WIRE_VARINT -> {
                    val (v, next) = readVarint(bytes, pos)
                    rejected = v
                    pos = next
                }
                fieldNumber == 2 && wireType == WIRE_LENGTH_DELIMITED -> {
                    val (start, end) = readDelimitedRange(bytes, pos, "error_message")
                    message = String(bytes, start, end - start, Charsets.UTF_8)
                    pos = end
                }
                else -> pos = skipField(bytes, pos, wireType)
            }
        }
        return OtlpPartialSuccess(rejected, message)
    }

    private fun readDelimitedRange(bytes: ByteArray, pos: Int, label: String): Pair<Int, Int> {
        val (len, start) = readVarint(bytes, pos)
        val remaining = (bytes.size - start).toLong()
        require(len in 0L..remaining) { "Truncated or invalid $label" }
        return start to (start + len.toInt())
    }

    private fun encodeSpan(span: OtlpSpanData): ByteArray = ProtoWriter().apply {
        writeBytes(1, span.traceId)
        writeBytes(2, span.spanId)
        if (span.parentSpanId.isNotEmpty()) writeBytes(4, span.parentSpanId)
        writeString(5, span.name)
        if (span.kind.wireValue != 0) writeVarint(6, span.kind.wireValue.toLong())
        writeFixed64(7, span.startTimeUnixNano)
        writeFixed64(8, span.endTimeUnixNano)
        span.attributes.forEach { (k, v) -> writeBytes(9, encodeKeyValue(k, v)) }
        span.events.forEach { writeBytes(11, encodeEvent(it)) }
        if (span.statusCode != 0 || span.statusMessage.isNotEmpty()) {
            val status = ProtoWriter().apply {
                if (span.statusMessage.isNotEmpty()) writeString(2, span.statusMessage)
                if (span.statusCode != 0) writeVarint(3, span.statusCode.toLong())
            }.toByteArray()
            writeBytes(15, status)
        }
    }.toByteArray()

    private fun encodeEvent(event: OtlpSpanEvent): ByteArray = ProtoWriter().apply {
        writeFixed64(1, event.timeUnixNano)
        writeString(2, event.name)
        event.attributes.forEach { (k, v) -> writeBytes(3, encodeKeyValue(k, v)) }
    }.toByteArray()

    private fun encodeKeyValue(key: String, value: OtlpAttrValue): ByteArray = ProtoWriter().apply {
        writeString(1, key)
        writeBytes(2, encodeAnyValue(value))
    }.toByteArray()

    private fun encodeAnyValue(value: OtlpAttrValue): ByteArray = ProtoWriter().apply {
        when (value) {
            is OtlpAttrValue.Str -> writeString(1, value.value)
            is OtlpAttrValue.BoolVal -> writeVarint(2, if (value.value) 1L else 0L)
            is OtlpAttrValue.IntVal -> writeVarint(3, value.value)
            is OtlpAttrValue.StrArray -> {
                val array = ProtoWriter().apply {
                    value.values.forEach { writeBytes(1, encodeAnyValue(OtlpAttrValue.Str(it))) }
                }.toByteArray()
                writeBytes(5, array)
            }
        }
    }.toByteArray()

    private fun hashBytes(seed: String, length: Int): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8)).copyOf(length)

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var pos = start
        var shift = 0
        var result = 0L
        while (pos < bytes.size && shift < 64) {
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
        }
        error("Invalid varint in OTLP response")
    }

    private fun skipField(bytes: ByteArray, pos: Int, wireType: Int): Int = when (wireType) {
        WIRE_VARINT -> readVarint(bytes, pos).second
        WIRE_FIXED64 -> (pos + 8).also { require(it <= bytes.size) { "Truncated fixed64" } }
        WIRE_LENGTH_DELIMITED -> readDelimitedRange(bytes, pos, "bytes").second
        5 -> (pos + 4).also { require(it <= bytes.size) { "Truncated fixed32" } }
        else -> error("Unsupported wire type: $wireType")
    }

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(field: Int, value: Long) {
            writeRawVarint((field.toLong() shl 3) or WIRE_VARINT.toLong())
            writeRawVarint(value)
        }

        fun writeFixed64(field: Int, value: Long) {
            writeRawVarint((field.toLong() shl 3) or WIRE_FIXED64.toLong())
            for (i in 0 until 8) out.write(((value ushr (i * 8)) and 0xFFL).toInt())
        }

        fun writeString(field: Int, value: String) = writeBytes(field, value.toByteArray(Charsets.UTF_8))

        fun writeBytes(field: Int, bytes: ByteArray) {
            writeRawVarint((field.toLong() shl 3) or WIRE_LENGTH_DELIMITED.toLong())
            writeRawVarint(bytes.size.toLong())
            out.write(bytes)
        }

        private fun writeRawVarint(raw: Long) {
            var v = raw
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
