package top.wkbin.taixu.harness.routing

import java.io.IOException
import kotlinx.coroutines.CancellationException
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.harness.FirstResponseTimeoutException
import top.wkbin.taixu.harness.LlmContextOverflowException
import top.wkbin.taixu.harness.LlmEmptyResponseException
import top.wkbin.taixu.harness.LlmInvalidOutputTokensException
import top.wkbin.taixu.harness.LlmOutputLimitException
import top.wkbin.taixu.harness.LlmRateLimitException
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.StreamChunkHandlingException
import top.wkbin.taixu.harness.TransientHttpException
import top.wkbin.taixu.harness.firstResponseTimeoutOrNull

/**
 * 模型组有序故障转移健康追踪器（Pure Kotlin、零平台依赖）。
 *
 * 设计约束：
 * - 不做轮询或随机加权分发，正常态始终按成员排序命中首个未冷却模型，最大化保留
 *   Anthropic Prompt Cache 与 OpenAI Responses 原生推理历史回放；
 * - 候选模型在耗尽自身多 Key 重试预算或遇到额度耗尽/首包超时后进入内存冷却窗口，
 *   后续请求在冷却期内直接命中下一顺位健康模型，到期自动探活恢复；
 * - 若组内全部候选均处于冷却期，按最早到期时间排序兜底尝试，绝不因全冷却静默返回空列表。
 */
class ModelFailoverTracker() {
    private var clock: () -> Long = System::currentTimeMillis

    internal constructor(nowMillis: () -> Long) : this() {
        this.clock = nowMillis
    }

    private data class CooldownEntry(
        val untilMillis: Long,
        val reason: String,
        val consecutiveFailures: Int,
    )

    private val cooldowns = LinkedHashMap<String, CooldownEntry>()
    private val latencyEwmaMs = LinkedHashMap<String, Double>()

    /**
     * 对已按组内 `sortOrder` 排列的候选列表做健康重排：
     * 1. 未冷却候选保持原优先级顺序在前；
     * 2. 冷却中候选按最早恢复时间排在末尾兜底。
     */
    @Synchronized
    fun orderCandidates(candidates: List<ModelConfig>): List<ModelConfig> {
        if (candidates.size <= 1) return candidates
        val now = clock()
        pruneStaleLocked(now)
        val healthy = ArrayList<ModelConfig>(candidates.size)
        val cooled = ArrayList<Pair<Long, ModelConfig>>()
        for (candidate in candidates) {
            val key = candidateKey(candidate)
            val entry = cooldowns[key]
            if (entry == null || entry.untilMillis <= now) {
                healthy += candidate
            } else {
                cooled += entry.untilMillis to candidate
            }
        }
        if (cooled.isEmpty()) return healthy
        cooled.sortBy { it.first }
        return healthy + cooled.map { it.second }
    }

    /** 判定本次失败是否允许跨模型故障转移。内容审核拒绝、本地流消费异常与协程取消永不跨模型重发。 */
    fun shouldFailover(throwable: Throwable, policy: ModelFallbackPolicy): Boolean {
        if (throwable is CancellationException || throwable is StreamChunkHandlingException) {
            return false
        }
        // 安全铁律：内容审核/安全策略拒绝绝不通过故障转移寻找更宽松的服务商绕过。
        if (ModelFailureClassifier.isContentModerationRefusal(throwable)) {
            return false
        }
        if (throwable is LlmContextOverflowException ||
            throwable is LlmInvalidOutputTokensException ||
            throwable is LlmOutputLimitException
        ) {
            return policy == ModelFallbackPolicy.ANY_ERROR
        }
        if (throwable is LlmRateLimitException ||
            throwable is TransientHttpException ||
            throwable is FirstResponseTimeoutException ||
            throwable is LlmEmptyResponseException ||
            throwable.firstResponseTimeoutOrNull() != null ||
            throwable is IOException
        ) {
            return true
        }
        return policy == ModelFallbackPolicy.ANY_ERROR
    }

    /** 记录候选模型故障并返回本次冷却时长（毫秒）。连续失败按指数翻倍并封顶 10 分钟。 */
    @Synchronized
    fun recordFailure(model: ModelConfig, throwable: Throwable): Long {
        val now = clock()
        pruneStaleLocked(now)
        val key = candidateKey(model)
        val previous = cooldowns[key]
        val failures = (previous?.consecutiveFailures ?: 0) + 1
        val durationMs = cooldownDurationMillis(throwable, failures)
        val previousUntil = previous?.untilMillis ?: 0L
        cooldowns[key] = CooldownEntry(
            untilMillis = maxOf(previousUntil, now + durationMs),
            reason = failureSummary(throwable),
            consecutiveFailures = failures,
        )
        while (cooldowns.size > MAX_TRACKED_CANDIDATES) {
            cooldowns.remove(cooldowns.keys.first())
        }
        return durationMs
    }

    @Synchronized
    fun recordSuccess(model: ModelConfig, latencyMs: Long? = null) {
        val key = candidateKey(model)
        cooldowns.remove(key)
        if (latencyMs != null && latencyMs >= 0L) {
            val prev = latencyEwmaMs[key]
            latencyEwmaMs[key] = if (prev == null) latencyMs.toDouble() else prev * 0.7 + latencyMs * 0.3
            while (latencyEwmaMs.size > MAX_TRACKED_CANDIDATES) {
                latencyEwmaMs.remove(latencyEwmaMs.keys.first())
            }
        }
    }

    @Synchronized
    fun recentLatencyMs(model: ModelConfig): Double? = latencyEwmaMs[candidateKey(model)]

    @Synchronized
    fun consecutiveFailures(model: ModelConfig): Int = cooldowns[candidateKey(model)]?.consecutiveFailures ?: 0

    @Synchronized
    fun isCoolingDown(model: ModelConfig): Boolean {
        val now = clock()
        val key = candidateKey(model)
        val entry = cooldowns[key] ?: return false
        if (entry.untilMillis + STREAK_RETENTION_MS <= now) {
            cooldowns.remove(key)
            return false
        }
        return entry.untilMillis > now
    }

    @Synchronized
    fun clear() {
        cooldowns.clear()
        latencyEwmaMs.clear()
    }

    private fun pruneStaleLocked(now: Long) {
        val iterator = cooldowns.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.untilMillis + STREAK_RETENTION_MS <= now) iterator.remove()
        }
    }

    companion object {
        private const val MAX_TRACKED_CANDIDATES = 256
        internal const val STREAK_RETENTION_MS = 15 * 60_000L
        internal const val QUOTA_EXHAUSTED_COOLDOWN_MS = 15 * 60 * 1_000L
        internal const val AUTH_COOLDOWN_MS = 5 * 60 * 1_000L
        internal const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 60_000L
        internal const val MAX_RATE_LIMIT_COOLDOWN_MS = 10 * 60 * 1_000L
        internal const val TRANSIENT_FAILURE_COOLDOWN_MS = 60_000L
        internal const val EXPONENTIAL_BASE_COOLDOWN_MS = 30_000L
        internal const val MAX_EXPONENTIAL_COOLDOWN_MS = 10 * 60 * 1_000L
        internal const val GENERIC_ERROR_COOLDOWN_MS = 3 * 60 * 1_000L

        fun candidateKey(model: ModelConfig): String =
            model.routeCandidateKey.ifBlank { "${model.provider}::${model.baseUrl}::${model.model}" }

        fun cooldownDurationMillis(throwable: Throwable, consecutiveFailures: Int = 1): Long = when {
            throwable is LlmRateLimitException && throwable.quotaExhausted -> QUOTA_EXHAUSTED_COOLDOWN_MS
            throwable is LlmRateLimitException && throwable.retryAfterSeconds != null -> {
                (throwable.retryAfterSeconds * 1_000L).coerceIn(5_000L, MAX_RATE_LIMIT_COOLDOWN_MS)
            }
            throwable is LlmRateLimitException && ModelFailureClassifier.isAuthOrQuotaFailure(throwable) ->
                AUTH_COOLDOWN_MS
            throwable is LlmRateLimitException -> DEFAULT_RATE_LIMIT_COOLDOWN_MS
            throwable is TransientHttpException && throwable.retryAfterSeconds != null -> {
                (throwable.retryAfterSeconds * 1_000L).coerceIn(5_000L, MAX_RATE_LIMIT_COOLDOWN_MS)
            }
            throwable is TransientHttpException -> exponentialCooldownMs(consecutiveFailures)
            throwable is FirstResponseTimeoutException || throwable.firstResponseTimeoutOrNull() != null ->
                exponentialCooldownMs(consecutiveFailures)
            throwable is LlmEmptyResponseException || throwable is IOException ->
                exponentialCooldownMs(consecutiveFailures)
            ModelFailureClassifier.isAuthOrQuotaFailure(throwable) -> AUTH_COOLDOWN_MS
            else -> GENERIC_ERROR_COOLDOWN_MS
        }

        private fun exponentialCooldownMs(consecutiveFailures: Int): Long =
            (EXPONENTIAL_BASE_COOLDOWN_MS shl (consecutiveFailures - 1).coerceIn(0, 5))
                .coerceAtMost(MAX_EXPONENTIAL_COOLDOWN_MS)

        fun failureSummary(throwable: Throwable): String = when {
            throwable is LlmRateLimitException && throwable.quotaExhausted -> "额度耗尽"
            throwable is LlmRateLimitException -> "请求限流(429)"
            throwable is TransientHttpException -> "服务异常(HTTP ${throwable.httpCode})"
            throwable is FirstResponseTimeoutException || throwable.firstResponseTimeoutOrNull() != null -> "首包响应超时"
            throwable is LlmEmptyResponseException -> "连续返回空响应"
            throwable is IOException -> "上游网络或服务异常"
            else -> throwable.message?.take(80)?.ifBlank { null } ?: (throwable::class.simpleName ?: "调用异常")
        }
    }
}
