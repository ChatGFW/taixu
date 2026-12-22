package top.wkbin.taixu.harness

import android.content.Context
import top.wkbin.taixu.harness.events.AgentEventLogger
import top.wkbin.taixu.harness.projection.SessionMessageProjector
import top.wkbin.taixu.harness.projection.SessionStateMirrors
import top.wkbin.taixu.harness.routing.ModelFailoverTracker

/**
 * 单轮请求内的故障转移游标：当主候选模型耗尽自身重试/触发配额耗尽或首包超时时，
 * 记录冷却窗口并推进到组内下一顺位候选模型。
 */
internal class ProviderFailoverSession(
    initialModel: ModelConfig,
    private val tracker: ModelFailoverTracker,
) {
    var current: ModelConfig = initialModel
        private set
    private val remaining = ArrayDeque(initialModel.fallbackCandidates)

    suspend fun advanceOrNull(
        sessId: String,
        cause: Throwable,
        stateMirrors: SessionStateMirrors,
        agentEventLogger: AgentEventLogger,
    ): ModelConfig? {
        if (remaining.isEmpty()) return null
        val failed = current
        if (!tracker.shouldFailover(cause, failed.fallbackPolicy)) return null
        val cooldownMs = tracker.recordFailure(failed, cause)
        val next = remaining.removeFirst()
        current = next
        val reason = ModelFailoverTracker.failureSummary(cause)
        val groupPrefix = failed.modelGroupName?.takeIf { it.isNotBlank() }?.let { "模型组「$it」" } ?: "故障转移"
        stateMirrors.providerActivity.retry(sessId, "model_failover")
        stateMirrors.setThinkingLive(sessId, false)
        stateMirrors.setStatus(sessId, "主模型受限，已自动切换至 ${next.name}（${next.model}）")
        agentEventLogger.log(
            sessId,
            "ModelFailover",
            "$groupPrefix：${failed.name}(${failed.model}) 不可用（$reason，冷却 ${cooldownMs / 1_000L}s），" +
                "自动切换至 ${next.name}(${next.model})",
            cause,
        )
        return next
    }

    fun hasNextCandidate(): Boolean = remaining.isNotEmpty()

    fun markSuccess(latencyMs: Long? = null) {
        tracker.recordSuccess(current, latencyMs)
    }
}

internal fun estimateModelToolSchemaTokens(model: ModelConfig): Int =
    if (model.capabilities.nativeTools) {
        ContextWindowPolicy.estimateToolDefinitionTokens(ProviderClient.buildDynamicTools(model))
    } else {
        0
    }

/** 首个响应看门狗到点：不按同模型网络中断重试，若无可用备选模型则给出明确说明。 */
internal suspend fun failFirstResponseTimeoutOutcome(
    context: Context,
    stateMirrors: SessionStateMirrors,
    messageProjector: SessionMessageProjector,
    agentEventLogger: AgentEventLogger,
    sessId: String,
    assistantId: String,
    error: FirstResponseTimeoutException,
): TurnProviderOutcome.Failed {
    stateMirrors.setThinkingLive(sessId, false)
    messageProjector.remove(sessId, assistantId)
    val seconds = (error.waitedMs / 1_000L).toInt().coerceAtLeast(1)
    val text = context.getString(R.string.harness_first_response_timeout, seconds)
    agentEventLogger.log(sessId, "FirstResponseTimeout", text, error)
    return TurnProviderOutcome.Failed(text)
}
