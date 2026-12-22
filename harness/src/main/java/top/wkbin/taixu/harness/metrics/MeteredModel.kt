package top.wkbin.taixu.harness.metrics

import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.ChatUsage
import top.wkbin.taixu.harness.LlmApiAdapter
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.core.LlmApi

/** 模型调用用途标签，用于区分主循环、压缩、摘要、子智能体等成本归属。 */
enum class UsagePurpose(val key: String) {
    MAIN("main"),
    COMPACTION("compaction"),
    SUMMARY("summary"),
    SUBAGENT("subagent"),
    PROACTIVE("proactive"),
    OTHER("other");

    companion object {
        fun of(key: String): UsagePurpose = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

/** 一次逻辑模型调用的来源标识。 */
data class UsageSource(
    val providerId: String,
    val modelId: String,
    val api: LlmApi,
    val purpose: UsagePurpose,
    val sessionKey: String? = null,
)

/** 单次模型调用的计量记录。 */
data class MeteredCallRecord(
    val source: UsageSource,
    val usage: ChatUsage?,
    val httpAttempts: Int,
    val durationMs: Long,
    val succeeded: Boolean,
    val cancelled: Boolean,
    val errorClass: String? = null,
    val recordedAtMs: Long,
)

/** 计量接收器；实现必须快速且不抛出阻断主调用链路的异常。 */
fun interface ModelUsageSink {
    fun record(entry: MeteredCallRecord)
}

/** 累计用量快照。 */
data class UsageTallySnapshot(
    val calls: Int = 0,
    val failedCalls: Int = 0,
    val httpAttempts: Int = 0,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val totalDurationMs: Long = 0L,
)

/**
 * 协程上下文级累计器：通过 `withContext(RunUsageTally())` 自动归集该作用域内所有
 * 经由 [MeteredLlmApiAdapter] 发出的模型调用（含重试与子调用）。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class RunUsageTally : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunUsageTally>

    private val calls = AtomicInteger()
    private val failedCalls = AtomicInteger()
    private val httpAttempts = AtomicInteger()
    private val inputTokens = AtomicLong()
    private val outputTokens = AtomicLong()
    private val cacheReadTokens = AtomicLong()
    private val cacheWriteTokens = AtomicLong()
    private val totalDurationMs = AtomicLong()

    fun record(entry: MeteredCallRecord) {
        calls.incrementAndGet()
        if (!entry.succeeded) failedCalls.incrementAndGet()
        httpAttempts.addAndGet(entry.httpAttempts.coerceAtLeast(0))
        totalDurationMs.addAndGet(entry.durationMs.coerceAtLeast(0L))
        entry.usage?.let { usage ->
            inputTokens.addAndGet(usage.inputTokens.coerceAtLeast(0L))
            outputTokens.addAndGet(usage.outputTokens.coerceAtLeast(0L))
            cacheReadTokens.addAndGet(usage.cacheReadTokens.coerceAtLeast(0L))
            cacheWriteTokens.addAndGet(usage.cacheWriteTokens.coerceAtLeast(0L))
        }
    }

    fun snapshot(): UsageTallySnapshot = UsageTallySnapshot(
        calls = calls.get(),
        failedCalls = failedCalls.get(),
        httpAttempts = httpAttempts.get(),
        inputTokens = inputTokens.get(),
        outputTokens = outputTokens.get(),
        cacheReadTokens = cacheReadTokens.get(),
        cacheWriteTokens = cacheWriteTokens.get(),
        totalDurationMs = totalDurationMs.get(),
    )
}

/** 协程上下文级调用用途标记。 */
class UsagePurposeContext(val purpose: UsagePurpose) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<UsagePurposeContext>
}

/** 有界内存账本，供调试面板与测试观察实时累计及近期调用明细。 */
class InMemoryModelUsageLedger(
    private val maxEntries: Int = 256,
) : ModelUsageSink {
    private val lock = Any()
    private val deque = ArrayDeque<MeteredCallRecord>(maxEntries.coerceAtLeast(1))
    private var tally = RunUsageTally()
    private val _totals = MutableStateFlow(UsageTallySnapshot())
    val totals: StateFlow<UsageTallySnapshot> = _totals.asStateFlow()

    override fun record(entry: MeteredCallRecord) {
        synchronized(lock) {
            if (maxEntries > 0) {
                while (deque.size >= maxEntries) deque.removeFirst()
                deque.addLast(entry)
            }
            tally.record(entry)
            _totals.value = tally.snapshot()
        }
    }

    fun recentRecords(): List<MeteredCallRecord> = synchronized(lock) { deque.toList() }

    fun clear() {
        synchronized(lock) {
            deque.clear()
            tally = RunUsageTally()
            _totals.value = UsageTallySnapshot()
        }
    }
}

/** 全局模型计量扇出器：默认落入内存账本 [ledger]，并支持挂载额外观察者。 */
object GlobalModelUsageMeter : ModelUsageSink {
    val ledger: InMemoryModelUsageLedger = InMemoryModelUsageLedger()
    private val extraSinks = CopyOnWriteArrayList<ModelUsageSink>()

    fun registerSink(sink: ModelUsageSink) {
        extraSinks.addIfAbsent(sink)
    }

    fun unregisterSink(sink: ModelUsageSink) {
        extraSinks.remove(sink)
    }

    override fun record(entry: MeteredCallRecord) {
        runCatching { ledger.record(entry) }
        extraSinks.forEach { sink -> runCatching { sink.record(entry) } }
    }
}

/**
 * 强制计量包装器：对 [inner] 的每次 [chat] 与 [chatStream] 调用无条件记录用量、耗时与成败。
 * 记账异常永远不会污染或中断模型调用结果。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class MeteredLlmApiAdapter(
    private val inner: LlmApiAdapter,
    private val sink: ModelUsageSink = GlobalModelUsageMeter,
    private val sessionKey: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : LlmApiAdapter {
    override val api: LlmApi get() = inner.api

    override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult =
        metered(model) { inner.chat(model, messages) }

    override suspend fun chatStream(
        model: ModelConfig,
        messages: List<ApiMessage>,
        onReasoning: (String) -> Unit,
        onToolProgress: (ToolCallStreamProgress) -> Unit,
        onDelta: (String) -> Unit,
    ): ChatResult = metered(model) {
        inner.chatStream(model, messages, onReasoning, onToolProgress, onDelta)
    }

    private suspend fun metered(model: ModelConfig, block: suspend () -> ChatResult): ChatResult {
        val ctx = currentCoroutineContext()
        val tally = ctx[RunUsageTally]
        val purpose = ctx[UsagePurposeContext]?.purpose ?: UsagePurpose.MAIN
        val source = UsageSource(
            providerId = model.provider,
            modelId = model.model,
            api = inner.api,
            purpose = purpose,
            sessionKey = sessionKey,
        )
        val startedAt = clock()
        return try {
            val result = block()
            val finishedAt = clock()
            emit(
                tally = tally,
                entry = MeteredCallRecord(
                    source = source,
                    usage = result.usage,
                    httpAttempts = 1,
                    durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
                    succeeded = true,
                    cancelled = false,
                    recordedAtMs = finishedAt,
                ),
            )
            result
        } catch (error: Throwable) {
            val finishedAt = clock()
            emit(
                tally = tally,
                entry = MeteredCallRecord(
                    source = source,
                    usage = null,
                    httpAttempts = 1,
                    durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
                    succeeded = false,
                    cancelled = error is CancellationException,
                    errorClass = error.javaClass.simpleName,
                    recordedAtMs = finishedAt,
                ),
            )
            throw error
        }
    }

    private fun emit(tally: RunUsageTally?, entry: MeteredCallRecord) {
        runCatching { tally?.record(entry) }
        runCatching { sink.record(entry) }
    }
}
