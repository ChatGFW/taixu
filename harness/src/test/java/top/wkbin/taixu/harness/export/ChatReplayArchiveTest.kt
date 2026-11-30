package top.wkbin.taixu.harness.export

import java.nio.charset.StandardCharsets
import javax.crypto.AEADBadTagException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.ChunkedText
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage

class ChatReplayArchiveTest {

    @Test
    fun redactsSecretsAndRoundTripsTxr1Envelope() {
        val redactor = SecretRedactor()
        val messages = listOf(
            UserMessage("u1", 1_000L, "用 Bearer secret-abc-token123456 测试"),
            ToolCall("t1", 2_000L, HarnessTool.BASE, JsonObject(mapOf("cmd" to JsonPrimitive("curl -H 'Authorization: Bearer my-secret-token-xyz'")))),
            ToolResult("r1", 3_000L, "t1", true, "api_key=sk-test1234567890abcdefg 正常"),
            AssistantText("a1", 4_000L, ChunkedText.of("已完成，手机号 13800138000 已核对。")),
        )

        val pkg = ChatReplayArchive.encrypt(messages, exportedAt = 9_000L, redactor = redactor)
        assertEquals(4, pkg.itemCount)
        assertEquals('T'.code.toByte(), pkg.envelopeBytes[0])
        assertEquals('X'.code.toByte(), pkg.envelopeBytes[1])
        assertEquals('R'.code.toByte(), pkg.envelopeBytes[2])
        assertEquals('1'.code.toByte(), pkg.envelopeBytes[3])

        val decryptedJson = String(ChatReplayArchive.decryptEnvelope(pkg.envelopeBytes, pkg.keyBase64Url), StandardCharsets.UTF_8)
        assertFalse(decryptedJson.contains("secret-abc-token123456"))
        assertFalse(decryptedJson.contains("sk-test1234567890abcdefg"))
        assertFalse(decryptedJson.contains("13800138000"))
        assertTrue(decryptedJson.contains("[REDACTED]"))
        assertTrue(decryptedJson.contains("[PHONE_REDACTED]"))

        val html = ChatReplayArchive.buildOfflineReplayHtml(pkg, exportedAt = 9_000L)
        assertTrue(html.contains(pkg.envelopeBase64))
        assertFalse(html.contains(pkg.keyBase64Url))
    }

    @Test
    fun rejectsWrongKeyAndTamperedEnvelope() {
        val pkg = ChatReplayArchive.encryptEnvelope("{\"hello\":\"taixu\"}".toByteArray())
        val wrongKey = ChatReplayArchive.encryptEnvelope("other".toByteArray()).keyBase64Url
        assertThrows(AEADBadTagException::class.java) {
            ChatReplayArchive.decryptEnvelope(pkg.envelopeBytes, wrongKey)
        }

        val badMagic = pkg.envelopeBytes.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            ChatReplayArchive.decryptEnvelope(badMagic, pkg.keyBase64Url)
        }
    }
}
