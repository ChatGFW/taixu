package top.wkbin.taixu.harness.routing

import top.wkbin.taixu.harness.LlmRateLimitException
import top.wkbin.taixu.harness.TransientHttpException

/**
 * 模型失败细粒度分类器（对照 Mika `FailoverPolicy` 适配）。
 *
 * 关键安全约束：
 * - 内容审核/安全策略拒绝（content_filter / content_policy_violation / moderation / safety refusal）
 *   **绝不允许**通过故障转移寻找更宽松的服务商绕过审核。
 */
internal object ModelFailureClassifier {
    private val MODERATION_MARKERS = listOf(
        "content_filter",
        "content_policy_violation",
        "content_policy",
        "content policy",
        "content moderation",
        "moderation",
        "safety_policy",
        "safety filter",
        "safety refusal",
        "blocked by safety",
        "inappropriate content",
        "prohibited_content",
        "risk control",
        "sensitive content",
        "内容安全",
        "内容审核",
        "违禁内容",
        "敏感内容",
    )

    private val AUTH_OR_QUOTA_MARKERS = listOf(
        "invalid_api_key",
        "unauthorized",
        "authentication",
        "insufficient_quota",
        "credit balance is too low",
        "billing",
        "quota exceeded",
        "account_deactivated",
    )

    private val MODEL_UNAVAILABLE_MARKERS = listOf(
        "model_not_found",
        "does not exist",
        "model not available",
        "not supported",
        "tools are not supported",
        "does not support tool",
        "function calling is not",
    )

    /** 判定错误是否属于上游内容审核或安全策略拒绝。此类错误永不触发跨模型 Failover。 */
    fun isContentModerationRefusal(throwable: Throwable): Boolean {
        val text = buildErrorText(throwable)
        if (text.isBlank()) return false
        return MODERATION_MARKERS.any { it in text }
    }

    /** 判定错误是否属于鉴权/额度类永久性失败（适用较长冷却窗口）。 */
    fun isAuthOrQuotaFailure(throwable: Throwable): Boolean {
        if (throwable is LlmRateLimitException && (throwable.quotaExhausted || throwable.httpCode in setOf(401, 402, 403))) {
            return true
        }
        val text = buildErrorText(throwable)
        return AUTH_OR_QUOTA_MARKERS.any { it in text }
    }

    /** 判定错误是否属于模型不存在、账号无权限或不支持工具调用。 */
    fun isModelUnavailableOrUnsupported(throwable: Throwable): Boolean {
        val text = buildErrorText(throwable)
        return MODEL_UNAVAILABLE_MARKERS.any { it in text }
    }

    /** 判定是否为长等待限流（如 Retry-After > 阈值），有备用候选时应优先切换而不是原地死等。 */
    fun shouldFastFailoverOnRateLimit(waitSeconds: Long, thresholdSeconds: Long = 5L): Boolean =
        waitSeconds > thresholdSeconds

    private fun buildErrorText(throwable: Throwable): String {
        val parts = ArrayList<String>(4)
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < 3) {
            current.message?.takeIf { it.isNotBlank() }?.let { parts += it.lowercase() }
            if (current is TransientHttpException && current.httpCode == 400) {
                parts += "http_400"
            }
            current = current.cause
            depth++
        }
        return parts.joinToString(" | ")
    }
}
