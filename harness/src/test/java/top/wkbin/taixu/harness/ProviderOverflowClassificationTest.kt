package top.wkbin.taixu.harness

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderOverflowClassificationTest {

    @Test
    fun `classifies prompt token count limit vs output token limit accurately`() {
        val copilotOverflow = ProviderClient.contextOverflowException(
            code = 400,
            rawBody = "prompt token count of 150,000 exceeds the limit of 128,000",
        )
        assertTrue(copilotOverflow is LlmContextOverflowException)

        val invalidOutputLimit = ProviderClient.contextOverflowException(
            code = 400,
            rawBody = "max_tokens exceeds the limit of 8192 for this model",
        )
        assertTrue(invalidOutputLimit is LlmInvalidOutputTokensException)
    }

    @Test
    fun `history preview centers on search query and avoids lone surrogate at boundary`() {
        val rocket = "\uD83D\uDE80"
        val longMatchText = "prefix ".repeat(35) + "TARGET_KEY_HERE" + " tail ".repeat(20)
        val msg = UserMessage(id = "m1", createdAt = 1L, text = longMatchText)

        val matchedPreview = HistoryReadPage.preview(listOf(msg), targetId = "m1", query = "target_key_here")
        assertTrue(matchedPreview.contains("TARGET_KEY_HERE"))
        assertTrue(matchedPreview.startsWith("…"))

        // Total prefix length before "用户：" is zero inside substring after "id=m1\n";
        // build text so char index 240 lands inside a surrogate pair: "用户：" (3 chars) + 118 rockets (236 chars) = 239 chars + next rocket at 239..240
        val boundaryMsg = UserMessage(id = "m2", createdAt = 2L, text = rocket.repeat(130))
        val unqueried = HistoryReadPage.preview(listOf(boundaryMsg), targetId = "m2")
        for (i in unqueried.indices) {
            val c = unqueried[i]
            assertFalse(c.isHighSurrogate() && (i + 1 >= unqueried.length || !unqueried[i + 1].isLowSurrogate()))
            assertFalse(c.isLowSurrogate() && (i == 0 || !unqueried[i - 1].isHighSurrogate()))
        }
    }
}
