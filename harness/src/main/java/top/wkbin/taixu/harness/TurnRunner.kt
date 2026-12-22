package top.wkbin.taixu.harness

import top.wkbin.taixu.harness.bot.TaskBudgetContext
import top.wkbin.taixu.harness.core.AgentTurnRunner
import top.wkbin.taixu.harness.core.ProviderTurnResult
import top.wkbin.taixu.harness.core.TurnLifecycle
import top.wkbin.taixu.harness.core.TurnOutcome
import top.wkbin.taixu.harness.groupchat.GroupReplyFreshness

sealed interface TurnProviderOutcome {
    data class Success(
        val result: ChatResult,
        val streamText: String,
        val usedModel: ModelConfig? = null,
    ) : TurnProviderOutcome
    data class Failed(val message: String) : TurnProviderOutcome
    data class SteerInterrupted(val keptText: String) : TurnProviderOutcome
}

/**
 * Protocol adapter for the pure Kotlin turn interpreter. HTTP results/textual tool protocols
 * remain here; publication barriers, finalization and continuation live in harness:core.
 */
class TurnRunner(
    private val normalizer: ProviderResponseNormalizer,
    private val groupFreshness: GroupReplyFreshness? = null,
) {
    private val core = AgentTurnRunner()

    suspend fun run(
        toolsEnabled: Boolean,
        callProvider: suspend () -> TurnProviderOutcome,
        observeResponse: suspend (NormalizedProviderResponse) -> Unit = {},
        persistAssistant: suspend (NormalizedProviderResponse) -> Unit,
        consumeFollowUps: suspend () -> Int,
        enforceToolLimit: suspend (List<ApiToolCallSpec>, ChatResult) -> List<ApiToolCallSpec>,
        executeTools: suspend (List<ApiToolCallSpec>, ChatResult) -> Boolean,
        remainingRounds: Int = Int.MAX_VALUE,
        lifecycle: TurnLifecycle<NormalizedProviderResponse>? = null,
        sessionId: String? = null,
        onLeakedToolCallRetry: (suspend (NormalizedProviderResponse, String) -> Unit)? = null,
        callProviderRetry: (suspend (List<ApiMessage>) -> TurnProviderOutcome)? = null,
    ): TurnOutcome = kotlinx.coroutines.withContext(sessionId?.let { TaskBudgetContext(it) } ?: kotlin.coroutines.EmptyCoroutineContext) {
        var retriedLeakedTool = false
        var steerInterruptedOutcome: TurnOutcome? = null
        val outcome = core.run(
            callProvider = {
                sessionId?.let { groupFreshness?.refresh(it) }
                when (val provider = callProvider()) {
                    is TurnProviderOutcome.Failed -> ProviderTurnResult.Failed(provider.message)
                    is TurnProviderOutcome.SteerInterrupted -> {
                        val pending = consumeFollowUps()
                        steerInterruptedOutcome = if (remainingRounds <= 1) {
                            TurnOutcome.RoundLimit(0, toolsHadSuccess = true)
                        } else {
                            TurnOutcome.Continue(0, toolsHadSuccess = true, followUpCount = pending)
                        }
                        ProviderTurnResult.Failed(STEER_INTERRUPT_SENTINEL)
                    }
                    is TurnProviderOutcome.Success -> {
                        val actualToolsEnabled = provider.usedModel?.let {
                            !it.pureChatMode && it.toolCallMode != ToolCallMode.DISABLED
                        } ?: toolsEnabled
                        var normalized = normalizer.normalize(provider.result, provider.streamText, actualToolsEnabled)
                            .copy(usedModel = provider.usedModel)
                        if (normalized.toolCalls.isEmpty() && normalized.hasLeakedToolCall && !retriedLeakedTool) {
                            retriedLeakedTool = true
                            val retryPrompt = LeakedToolCallDetector.retryPrompt(normalized.leakedToolName)
                            onLeakedToolCallRetry?.invoke(normalized, retryPrompt)
                            val retryOutcome = if (callProviderRetry != null) {
                                callProviderRetry(
                                    listOf(
                                        ApiMessage(role = "assistant", content = normalized.rawText),
                                        ApiMessage(role = "user", content = retryPrompt),
                                    ),
                                )
                            } else {
                                callProvider()
                            }
                            when (val retry = retryOutcome) {
                                is TurnProviderOutcome.Failed -> return@run ProviderTurnResult.Failed(retry.message)
                                is TurnProviderOutcome.SteerInterrupted -> {
                                    val pending = consumeFollowUps()
                                    steerInterruptedOutcome = if (remainingRounds <= 1) {
                                        TurnOutcome.RoundLimit(0, toolsHadSuccess = true)
                                    } else {
                                        TurnOutcome.Continue(0, toolsHadSuccess = true, followUpCount = pending)
                                    }
                                    return@run ProviderTurnResult.Failed(STEER_INTERRUPT_SENTINEL)
                                }
                                is TurnProviderOutcome.Success -> {
                                    val retryToolsEnabled = retry.usedModel?.let {
                                        !it.pureChatMode && it.toolCallMode != ToolCallMode.DISABLED
                                    } ?: toolsEnabled
                                    normalized = normalizer.normalize(retry.result, retry.streamText, retryToolsEnabled)
                                        .copy(usedModel = retry.usedModel)
                                }
                            }
                        }
                        ProviderTurnResult.Success(normalized)
                    }
                }
            },
            observeResponse = observeResponse,
            persistAssistant = persistAssistant,
            consumeFollowUps = {
                consumeFollowUps() + (sessionId?.let { groupFreshness?.refresh(it, beforeCompletion = true) } ?: 0)
            },
            enforceToolLimit = { calls, response -> enforceToolLimit(calls, response.result) },
            executeTools = { calls, response -> executeTools(calls, response.result) },
            remainingRounds = remainingRounds,
            lifecycle = lifecycle,
        )
        steerInterruptedOutcome ?: outcome
    }

    private companion object {
        const val STEER_INTERRUPT_SENTINEL = "__taixu_steer_interrupted__"
    }
}
