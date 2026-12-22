package top.wkbin.taixu.harness.compaction

import kotlin.math.ceil
import top.wkbin.taixu.harness.ApiProtocol
import top.wkbin.taixu.harness.ChatUsage
import top.wkbin.taixu.harness.messagePromptTokens

/**
 * 真实用量锚点校准器（对照 Mika `UsageMeter` / `ContextLimits` 适配）。
 *
 * 按会话维护最近一次来自服务端的真实 token 锚点与平滑校准比值（实际 / 粗估），
 * 并提供压缩回差判定（避免固定开销较大时每步反复触发压缩）。
 *
 * 线程安全：内部状态通过 `@Synchronized` 保护，供并发会话共享单例使用。
 */
class UsageCalibrationMeter {
    private data class Anchor(
        val modelKey: String,
        val inputTokens: Long,
        val resentOutputTokens: Long,
        val estimatedAtAnchor: Int,
        val messageCountAtAnchor: Int,
    )

    private data class SessionState(
        var anchor: Anchor? = null,
        var calibratedRatio: Double = DEFAULT_RATIO,
        var lastCompactedAtTokens: Int? = null,
    )

    private val sessions = LinkedHashMap<String, SessionState>()

    /** 记录服务端返回的真实 usage，更新该会话锚点并 EMA 平滑校准比值。 */
    @Synchronized
    fun recordActualUsage(
        sessionId: String,
        modelKey: String,
        usage: ChatUsage,
        estimatedTotalTokens: Int,
        messageCount: Int,
        protocol: ApiProtocol = ApiProtocol.OPENAI,
    ) {
        val actualInput = usage.messagePromptTokens(protocol)?.toLong() ?: usage.inputTokens
        if (sessionId.isBlank() || actualInput <= 0L) return
        val state = getOrCreateLocked(sessionId)
        if (estimatedTotalTokens > 0) {
            val observedRatio = (actualInput.toDouble() / estimatedTotalTokens.toDouble())
                .coerceIn(MIN_RATIO, MAX_RATIO)
            state.calibratedRatio = (state.calibratedRatio * (1.0 - EMA_ALPHA) + observedRatio * EMA_ALPHA)
                .coerceIn(MIN_RATIO, MAX_RATIO)
        }
        val resent = (usage.outputTokens - usage.reasoningTokens).coerceAtLeast(0L)
        state.anchor = Anchor(
            modelKey = modelKey,
            inputTokens = actualInput,
            resentOutputTokens = resent,
            estimatedAtAnchor = estimatedTotalTokens.coerceAtLeast(0),
            messageCountAtAnchor = messageCount.coerceAtLeast(0),
        )
    }

    /** 返回当前会话已校准的「真实 / 粗估」比值。无记录时返回保守默认值 [DEFAULT_RATIO]。 */
    @Synchronized
    fun ratioFor(sessionId: String): Double =
        sessions[sessionId]?.calibratedRatio ?: DEFAULT_RATIO

    /** 返回是否存在有效真实锚点（且校准比值已由服务端数据修正）。 */
    @Synchronized
    fun hasAnchor(sessionId: String): Boolean = sessions[sessionId]?.anchor != null

    /**
     * 估算下一次请求整份输入 token：
     * - 同模型且消息数未倒退时，以最近真实锚点为基础叠加增量估算（乘校准比值）；
     * - 无锚点或切换模型时，按当前总估算乘校准比值返回。
     */
    @Synchronized
    fun effectiveInputTokens(
        sessionId: String,
        modelKey: String,
        currentEstimatedTotal: Int,
        currentMessageCount: Int,
    ): Int {
        val safeEstimate = currentEstimatedTotal.coerceAtLeast(0)
        val state = sessions[sessionId] ?: return scale(safeEstimate, DEFAULT_RATIO)
        val anchor = state.anchor
        if (anchor == null || anchor.modelKey != modelKey || currentMessageCount < anchor.messageCountAtAnchor) {
            return scale(safeEstimate, state.calibratedRatio)
        }
        val deltaEstimate = (safeEstimate - anchor.estimatedAtAnchor).coerceAtLeast(0)
        val anchoredTotal = anchor.inputTokens + anchor.resentOutputTokens + scale(deltaEstimate, state.calibratedRatio)
        return anchoredTotal.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /** 标记会话刚完成一次压缩：清空旧锚点并记录压缩后的估算基线，用于回差防抖。 */
    @Synchronized
    fun markCompacted(sessionId: String, postCompactionTokens: Int) {
        if (sessionId.isBlank()) return
        val state = getOrCreateLocked(sessionId)
        state.anchor = null
        state.lastCompactedAtTokens = postCompactionTokens.coerceAtLeast(0)
    }

    /**
     * 压缩回差判定：刚完成压缩后，若当前估算尚未增长出一个余量步长且距可用窗口仍有安全空间，
     * 跳过重复压缩，避免固定开销较大时每轮抖动触发 LLM 摘要。
     */
    @Synchronized
    fun shouldSkipCompactionForHysteresis(
        sessionId: String,
        currentTokens: Int,
        foldingLimit: Int,
        budgetTokens: Int,
    ): Boolean {
        val lastCompacted = sessions[sessionId]?.lastCompactedAtTokens ?: return false
        if (foldingLimit <= 0 || budgetTokens <= 0) return false
        val margin = minOf(MAX_HYSTERESIS_MARGIN_TOKENS, budgetTokens / 4).coerceAtLeast(1)
        val grewEnough = currentTokens - lastCompacted >= margin
        val nearHardCeiling = currentTokens >= foldingLimit + margin
        return !grewEnough && !nearHardCeiling
    }

    /** 清除会话的锚点与回差状态（会话重置或诊断清理时调用）。 */
    @Synchronized
    fun clearSession(sessionId: String) {
        sessions.remove(sessionId)
    }

    private fun getOrCreateLocked(sessionId: String): SessionState {
        sessions[sessionId]?.let { return it }
        while (sessions.size >= MAX_TRACKED_SESSIONS) {
            val eldest = sessions.keys.firstOrNull() ?: break
            sessions.remove(eldest)
        }
        return SessionState().also { sessions[sessionId] = it }
    }

    companion object {
        const val DEFAULT_RATIO = 1.2
        const val MIN_RATIO = 0.6
        const val MAX_RATIO = 2.2
        const val MAX_HYSTERESIS_MARGIN_TOKENS = 13_000
        private const val EMA_ALPHA = 0.3
        private const val MAX_TRACKED_SESSIONS = 128

        private fun scale(tokens: Int, ratio: Double): Int =
            ceil(tokens.coerceAtLeast(0) * ratio).toInt().coerceAtLeast(0)
    }
}
