package top.wkbin.taixu.ui.chat

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSecretMaskerTest {
    @Test
    fun `visually masks api keys urls and pem blocks while keeping length identical`() {
        val apiKey = "sk-proj-1234567890abcdefghijklmnop"
        val url = "https://alice:s3cr3tPass@git.example.com/repo.git"
        val pem = "-----BEGIN PRIVATE KEY-----\nMIIBVQIBADANBgkqhkiG9w\n-----END PRIVATE KEY-----"
        val input = "部署 @Git 敏捷工作流 key=$apiKey repo=$url\n$pem"

        val masked = ChatSecretMasker.maskPreservingLength(input)
        assertEquals(input.length, masked.length)
        assertFalse(masked.contains("90abcdefghijklmnop"))
        assertTrue(masked.contains("sk-proj-"))
        assertFalse(masked.contains("s3cr3tPass"))
        assertTrue(masked.contains("https://alice:**********@git.example.com/repo.git"))
        assertTrue(masked.contains("-----BEGIN PRIVATE KEY-----"))
        assertTrue(masked.contains("-----END PRIVATE KEY-----"))
        assertFalse(masked.contains("MIIBVQIBADANBgkqhkiG9w"))

        // 验证格式封装后只保留真实的 @Git 敏捷工作流 高亮，不误标 url 中的 @git.example.com
        val annotated = formatUserBubbleText(
            rawText = input,
            knownNames = listOf("Git 敏捷工作流"),
            mentionColor = Color.Blue,
            mentionBg = Color.Cyan,
        )
        assertEquals(1, annotated.spanStyles.size)
        val span = annotated.spanStyles.single()
        assertEquals("@Git 敏捷工作流", input.substring(span.start, span.end))
    }
}
