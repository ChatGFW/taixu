package top.wkbin.taixu.harness.routing

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.harness.FirstResponseTimeoutException
import top.wkbin.taixu.harness.LlmContextOverflowException
import top.wkbin.taixu.harness.LlmRateLimitException
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.StreamChunkHandlingException
import top.wkbin.taixu.harness.TransientHttpException

class ModelFailoverTrackerTest {

    private fun candidate(key: String, model: String): ModelConfig = ModelConfig(
        name = model,
        provider = "Custom",
        model = model,
        baseUrl = "https://example.com/v1",
        apiKey = "k",
        routeCandidateKey = key,
    )

    @Test
    fun `healthy candidates preserve configured priority order and recover after cooldown`() {
        var now = 1_000L
        val tracker = ModelFailoverTracker { now }
        val claude = candidate("p1::claude", "claude-sonnet-4")
        val gpt = candidate("p2::gpt-4o", "gpt-4o")
        val deepseek = candidate("p3::deepseek", "deepseek-chat")
        val chain = listOf(claude, gpt, deepseek)

        assertEquals(listOf("claude-sonnet-4", "gpt-4o", "deepseek-chat"), tracker.orderCandidates(chain).map { it.model })

        val cooldownMs = tracker.recordFailure(claude, LlmRateLimitException("rate limited", retryAfterSeconds = 30))
        assertEquals(30_000L, cooldownMs)
        assertTrue(tracker.isCoolingDown(claude))
        assertEquals(listOf("gpt-4o", "deepseek-chat", "claude-sonnet-4"), tracker.orderCandidates(chain).map { it.model })

        now += 30_001L
        assertFalse(tracker.isCoolingDown(claude))
        assertEquals(listOf("claude-sonnet-4", "gpt-4o", "deepseek-chat"), tracker.orderCandidates(chain).map { it.model })
    }

    @Test
    fun `when all candidates are cooled earliest expiring candidate is placed first`() {
        var now = 10_000L
        val tracker = ModelFailoverTracker { now }
        val claude = candidate("p1::claude", "claude-sonnet-4")
        val gpt = candidate("p2::gpt-4o", "gpt-4o")

        tracker.recordFailure(claude, LlmRateLimitException("quota out", quotaExhausted = true))
        tracker.recordFailure(gpt, TransientHttpException("503", httpCode = 503, retryAfterSeconds = 15))

        val ordered = tracker.orderCandidates(listOf(claude, gpt))
        assertEquals(listOf("gpt-4o", "claude-sonnet-4"), ordered.map { it.model })

        tracker.recordSuccess(claude)
        assertFalse(tracker.isCoolingDown(claude))
        assertEquals(listOf("claude-sonnet-4", "gpt-4o"), tracker.orderCandidates(listOf(claude, gpt)).map { it.model })
    }

    @Test
    fun `fallback policy distinguishes retryable outages from non-failover errors`() {
        val tracker = ModelFailoverTracker()

        assertFalse(tracker.shouldFailover(CancellationException("stop"), ModelFallbackPolicy.ANY_ERROR))
        assertFalse(
            tracker.shouldFailover(
                StreamChunkHandlingException("local bug", IllegalStateException()),
                ModelFallbackPolicy.ANY_ERROR,
            ),
        )

        assertTrue(tracker.shouldFailover(LlmRateLimitException("429"), ModelFallbackPolicy.RETRYABLE_FAILURES))
        assertTrue(tracker.shouldFailover(FirstResponseTimeoutException(90_000L), ModelFallbackPolicy.RETRYABLE_FAILURES))
        assertTrue(tracker.shouldFailover(IOException("reset"), ModelFallbackPolicy.RETRYABLE_FAILURES))

        assertFalse(tracker.shouldFailover(LlmContextOverflowException("too long"), ModelFallbackPolicy.RETRYABLE_FAILURES))
        assertTrue(tracker.shouldFailover(LlmContextOverflowException("too long"), ModelFallbackPolicy.ANY_ERROR))
        assertFalse(tracker.shouldFailover(IllegalArgumentException("400 bad param"), ModelFallbackPolicy.RETRYABLE_FAILURES))
        assertTrue(tracker.shouldFailover(IllegalArgumentException("400 bad param"), ModelFallbackPolicy.ANY_ERROR))
    }
}
