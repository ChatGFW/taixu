package top.wkbin.taixu.harness.diagnostics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtlpTraceAndDiffTest {

    @Test
    fun `firstChangedBlock classifies first same append removed and modified`() {
        val s1 = listOf("model" to "m1", "system" to "sys1", "messages[1] user" to "u1")
        assertEquals("first", RequestBlockDiff.firstChangedBlock(null, s1))
        assertEquals("same", RequestBlockDiff.firstChangedBlock(s1, s1))

        val appended = s1 + ("messages[2] assistant" to "a1")
        assertEquals("append messages[2] assistant", RequestBlockDiff.firstChangedBlock(s1, appended))

        val removedTail = listOf("model" to "m1", "system" to "sys1")
        assertEquals("removed messages[1] user", RequestBlockDiff.firstChangedBlock(s1, removedTail))

        val removedMiddle = listOf("model" to "m1", "messages[1] user" to "u1")
        assertEquals("removed system", RequestBlockDiff.firstChangedBlock(s1, removedMiddle))

        val modified = listOf("model" to "m1", "system" to "sys2", "messages[1] user" to "u1")
        assertEquals("system", RequestBlockDiff.firstChangedBlock(s1, modified))
    }

    @Test
    fun `requestDiagnosticsStore records firstChangedBlock and updates cacheMonitor stats`() {
        val store = RequestDiagnosticsStore(redactor = { it })
        val body1 = """{"model":"gpt-4o","system":"rules","messages":[{"role":"user","content":"hi"}]}"""
        val body2 = """{"model":"gpt-4o","system":"rules","messages":[{"role":"user","content":"hi"},{"role":"assistant","content":"yo"}]}"""
        val body3 = """{"model":"gpt-4o","system":"rules-v2","messages":[{"role":"user","content":"hi"},{"role":"assistant","content":"yo"}]}"""

        store.record("sess-1", "op-1", 1, 1, "openai", body1, body1.length.toLong())
        assertEquals("first", store.snapshots.value["sess-1"]!!.last().firstChangedBlock)
        assertEquals("first", store.promptCacheStats.value["sess-1"]?.lastFirstChangedBlock)

        store.record("sess-1", "op-1", 2, 1, "openai", body2, body2.length.toLong())
        assertEquals("append messages[2] assistant", store.snapshots.value["sess-1"]!!.last().firstChangedBlock)
        assertEquals("append messages[2] assistant", store.promptCacheStats.value["sess-1"]?.lastFirstChangedBlock)

        store.record("sess-1", "op-1", 3, 1, "openai", body3, body3.length.toLong())
        assertEquals("system", store.snapshots.value["sess-1"]!!.last().firstChangedBlock)
        assertEquals("system", store.promptCacheStats.value["sess-1"]?.lastFirstChangedBlock)

        store.removeSession("sess-1")
        assertNull(store.snapshots.value["sess-1"])
        assertNull(store.promptCacheStats.value["sess-1"])
        // 已删除的会话在 archive 中禁止回填；新会话或新实例基线均应重新从 "first" 开始
        store.record("sess-1", "op-2", 1, 1, "openai", body1, body1.length.toLong())
        assertNull(store.snapshots.value["sess-1"])
        assertEquals("first", store.promptCacheStats.value["sess-1"]?.lastFirstChangedBlock)
        store.record("sess-2", "op-2", 1, 1, "openai", body1, body1.length.toLong())
        assertEquals("first", store.snapshots.value["sess-2"]!!.last().firstChangedBlock)
        store.close()
    }

    @Test
    fun `otlp encoder produces valid wire format and zip archive and decodes partial success`() {
        val snap = RequestContextSnapshot(
            sessionId = "s-otlp",
            operationId = "op-1",
            round = 1,
            attempt = 1,
            capturedAt = 1_700_000_000_000L,
            protocol = "openai",
            bodyBytes = 123L,
            sections = listOf(RequestContextSection("system", "hello", "abc123")),
            previewTruncated = false,
            firstChangedBlock = "first",
        )
        val pb = OtlpTraceEncoder.encodeFromSnapshots("s-otlp", listOf(snap))
        assertTrue(pb.isNotEmpty())
        assertEquals(0x0A, pb[0].toInt() and 0xFF) // field 1 (resource_spans), length-delimited
        assertTrue(String(pb, Charsets.UTF_8).contains("TaiXu"))
        assertTrue(String(pb, Charsets.UTF_8).contains("taixu.context.first_changed_block"))

        val zipBytes = ByteArrayOutputStream().also {
            OtlpTraceEncoder.writeZipArchive(it, pb, listOf(snap, snap.copy(operationId = "op-2")))
        }.toByteArray()
        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries += entry.name
            }
        }
        assertTrue("trace.pb" in entries)
        assertTrue("requests/op-1-r1-a1.txt" in entries)
        assertTrue("requests/op-2-r1-a1.txt" in entries)

        // 构造 ExportTraceServiceResponse { partial_success { rejected_spans: 2, error_message: "rate" } }
        val inner = byteArrayOf(0x08, 0x02, 0x12, 0x04) + "rate".toByteArray(Charsets.UTF_8)
        val responsePb = byteArrayOf(0x0A, inner.size.toByte()) + inner
        val decoded = OtlpTraceEncoder.decodeExportResponse(responsePb)
        assertEquals(2L, decoded.rejectedSpans)
        assertEquals("rate", decoded.errorMessage)
    }

    @Test
    fun `otlp sender validates endpoints headers and handles MockWebServer receipts`() = runBlocking {
        assertNotNull(OtlpTraceSender.validateEndpoint("https://collector.example.com/v1/traces"))
        assertNotNull(OtlpTraceSender.validateEndpoint("http://127.0.0.1:4318/v1/traces"))
        assertNotNull(OtlpTraceSender.validateEndpoint("http://localhost:4318/v1/traces"))
        assertNull(OtlpTraceSender.validateEndpoint("http://example.com/v1/traces"))
        assertNull(OtlpTraceSender.validateEndpoint("http://169.254.169.254/latest/meta-data/"))
        assertNull(OtlpTraceSender.validateEndpoint("http://[fe80::1]:4318/v1/traces"))
        assertNull(OtlpTraceSender.validateEndpoint("https://user:pass@example.com/v1/traces"))
        assertNull(OtlpTraceSender.validateEndpoint("https://example.com/v1/traces#frag"))

        assertTrue(OtlpTraceSender.isValidHeader("Authorization", "Bearer abc"))
        assertTrue(OtlpTraceSender.isValidHeader("", ""))
        assertTrue(!OtlpTraceSender.isValidHeader("Host", "evil.com"))
        assertTrue(!OtlpTraceSender.isValidHeader("Cookie", "a=b"))
        assertTrue(!OtlpTraceSender.isValidHeader("X-Bad", "line1\nline2"))

        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient()
            val url = server.url("/v1/traces").toString()
            val payload = byteArrayOf(0x0A, 0x00)

            // Accepted (empty protobuf ack)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/x-protobuf")
                    .setBody(Buffer()),
            )
            assertEquals(OtlpReceipt.Accepted, OtlpTraceSender.send(payload, url, "X-Api-Key", "k1", client))
            val recorded = server.takeRequest()
            assertEquals("k1", recorded.getHeader("X-Api-Key"))
            assertTrue(recorded.getHeader("Content-Type")!!.startsWith("application/x-protobuf"))

            // Rejected spans
            val inner = byteArrayOf(0x08, 0x03, 0x12, 0x03) + "bad".toByteArray(Charsets.UTF_8)
            val ackRejected = byteArrayOf(0x0A, inner.size.toByte()) + inner
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/x-protobuf")
                    .setBody(Buffer().write(ackRejected)),
            )
            assertEquals(OtlpReceipt.Rejected(3L, "bad"), OtlpTraceSender.send(payload, url, clientOverride = client))

            // Warning only
            val warnInner = byteArrayOf(0x12, 0x04) + "warn".toByteArray(Charsets.UTF_8)
            val ackWarn = byteArrayOf(0x0A, warnInner.size.toByte()) + warnInner
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/x-protobuf")
                    .setBody(Buffer().write(ackWarn)),
            )
            assertEquals(
                OtlpReceipt.AcceptedWithWarning("warn"),
                OtlpTraceSender.send(payload, url, clientOverride = client),
            )

        // HTTP error
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(OtlpReceipt.HttpError(503), OtlpTraceSender.send(payload, url, clientOverride = client))

        // Malformed truncated protobuf must fail cleanly with IOException (never hang or crash callback).
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/x-protobuf")
                .setBody(Buffer().write(byteArrayOf(0x0A, 0x10, 0x08))),
        )
        var malformedErr = false
        try { OtlpTraceSender.send(payload, url, clientOverride = client) } catch (_: java.io.IOException) { malformedErr = true }
        assertTrue(malformedErr)

        // 64-bit varint length with high bit set must fail cleanly without silent Int truncation.
        val overflowBytes = byteArrayOf(
            0x0A,
            0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10,
        )
        var overflowErr = false
        try { OtlpTraceEncoder.decodeExportResponse(overflowBytes) } catch (_: IllegalArgumentException) { overflowErr = true }
        assertTrue(overflowErr)
        } finally {
            server.shutdown()
        }
    }
}
