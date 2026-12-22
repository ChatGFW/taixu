package top.wkbin.taixu.harness.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.harness.LlmRateLimitException
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.TransientHttpException

class ModelFailoverEnhancementTest {

    private fun model(key: String): ModelConfig = ModelConfig(
        name = key,
        provider = "Custom",
        model = key,
        baseUrl = "https://example.com/v1",
        apiKey = "k",
        routeCandidateKey = key,
    )

    @Test
    fun `content moderation refusal never triggers failover regardless of policy`() {
        val tracker = ModelFailoverTracker()
        val errors = listOf(
            IllegalStateException("HTTP 400: content_policy_violation"),
            LlmRateLimitException("blocked by safety filter", httpCode = 403),
            RuntimeException("upstream risk control rejected request"),
            RuntimeException("触发内容审核策略"),
        )
        for (error in errors) {
            assertTrue(ModelFailureClassifier.isContentModerationRefusal(error))
            assertFalse(tracker.shouldFailover(error, ModelFallbackPolicy.RETRYABLE_FAILURES))
            assertFalse(tracker.shouldFailover(error, ModelFallbackPolicy.ANY_ERROR))
        }
    }

    @Test
    fun `transient failures apply exponential cooldown and reset on success with latency EMA`() {
        var now = 10_000L
        val tracker = ModelFailoverTracker { now }
        val primary = model("p1::m1")

        val first = tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503))
        val second = tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503))
        val third = tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503))
        assertEquals(30_000L, first)
        assertEquals(60_000L, second)
        assertEquals(120_000L, third)
        assertEquals(3, tracker.consecutiveFailures(primary))

        tracker.recordSuccess(primary, latencyMs = 1_000L)
        assertEquals(0, tracker.consecutiveFailures(primary))
        assertEquals(1_000.0, tracker.recentLatencyMs(primary)!!, 1e-4)

        tracker.recordSuccess(primary, latencyMs = 2_000L)
        assertEquals(1_300.0, tracker.recentLatencyMs(primary)!!, 1e-4)

        val afterReset = tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503))
        assertEquals(30_000L, afterReset)

        // Advancing clock past cooldown expiry must still escalate consecutive failures!
        now += 31_000L
        assertFalse(tracker.isCoolingDown(primary))
        assertEquals(60_000L, tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503)))
        now += 61_000L
        assertFalse(tracker.isCoolingDown(primary))
        assertEquals(120_000L, tracker.recordFailure(primary, TransientHttpException("503", httpCode = 503)))
        assertEquals(3, tracker.consecutiveFailures(primary))
    }

    @Test
    fun `long retry-after triggers fast failover hint`() {
        assertFalse(ModelFailureClassifier.shouldFastFailoverOnRateLimit(5L))
        assertTrue(ModelFailureClassifier.shouldFastFailoverOnRateLimit(6L))
        assertTrue(ModelFailureClassifier.shouldFastFailoverOnRateLimit(30L))
    }
}
