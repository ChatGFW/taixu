package top.wkbin.taixu.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.floor
import kotlin.math.max
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive

internal val LocalSmoothTextReveal = staticCompositionLocalOf<SmoothTextRevealCoordinator?> { null }
internal val LocalRevealBlockIndex = staticCompositionLocalOf { 0 }

@Immutable
internal data class RevealBlockKey(val blockIndex: Int, val subIndex: Int = 0) : Comparable<RevealBlockKey> {
    override fun compareTo(other: RevealBlockKey): Int {
        val cmp = blockIndex.compareTo(other.blockIndex)
        return if (cmp != 0) cmp else subIndex.compareTo(other.subIndex)
    }
}

/**
 * 单条流式回答的帧级显现协调器：
 * 解析和文本排版仅在目标文本变化时发生；帧间推进只更新普通字段并触发 `invalidateDraw()`，
 * 仅在显现跨入新行时请求一次测量增长高度，全程不写 Compose State，零重组。
 */
@Stable
internal class SmoothTextRevealCoordinator {
    private val records = sortedMapOf<RevealBlockKey, RevealRecord>()
    private val wakeups = Channel<Unit>(capacity = Channel.CONFLATED)
    private val drainedState = MutableStateFlow(true)
    private var animationsPaused = false

    val drained: StateFlow<Boolean> = drainedState

    fun pauseAnimationsAndCatchUp() {
        animationsPaused = true
        records.values.forEach(::completeRecord)
        updateDrainedState()
        wakeups.trySend(Unit)
    }

    fun resumeAnimationsAfterCatchUp() {
        records.values.forEach(::completeRecord)
        updateDrainedState()
        animationsPaused = false
        wakeups.trySend(Unit)
    }

    fun retainBlockRange(blockCount: Int) {
        val iterator = records.iterator()
        var removedPending = false
        while (iterator.hasNext()) {
            val (key, record) = iterator.next()
            if (key.blockIndex >= blockCount) {
                removedPending = removedPending || record.progress < record.targetCount
                iterator.remove()
            }
        }
        if (removedPending || records.none { (_, r) -> r.progress < r.targetCount }) {
            updateDrainedState()
        }
        wakeups.trySend(Unit)
    }

    fun attach(
        key: RevealBlockKey,
        node: SmoothTextRevealNode,
        text: String?,
        layoutResult: TextLayoutResult?,
        atomicSpans: List<RevealAtomicSpan> = emptyList(),
    ) {
        val record = records.getOrPut(key) { RevealRecord(key) }
        record.node = node
        if (text != null && layoutResult != null) {
            updateRecord(record, text, layoutResult, atomicSpans)
        }
        wakeups.trySend(Unit)
    }

    fun detach(key: RevealBlockKey, node: SmoothTextRevealNode) {
        val record = records[key]?.takeIf { it.node === node } ?: return
        record.node = null
        completeRecord(record)
        updateDrainedState()
        wakeups.trySend(Unit)
    }

    fun updateLayout(
        key: RevealBlockKey,
        node: SmoothTextRevealNode?,
        text: String,
        layoutResult: TextLayoutResult,
        atomicSpans: List<RevealAtomicSpan> = emptyList(),
    ) {
        val record = records.getOrPut(key) { RevealRecord(key) }
        if (node != null) record.node = node
        updateRecord(record, text, layoutResult, atomicSpans)
        wakeups.trySend(Unit)
    }

    fun drawSnapshot(key: RevealBlockKey): RevealDrawSnapshot? {
        val record = records[key] ?: return null
        if (record.layoutResult == null) return null
        return record.drawSnapshot
    }

    suspend fun runFrameClock() {
        while (currentCoroutineContext().isActive) {
            if (firstPendingRecord() == null) {
                updateDrainedState()
                wakeups.receive()
                continue
            }
            drainedState.value = false
            var previousFrameNanos = withFrameNanos { it }
            while (currentCoroutineContext().isActive) {
                if (firstPendingRecord() == null) break
                val frameNanos = withFrameNanos { it }
                val elapsedSeconds = ((frameNanos - previousFrameNanos) / NANOS_PER_SECOND)
                    .coerceIn(0f, MAX_FRAME_DELTA_SECONDS)
                previousFrameNanos = frameNanos

                val totalBacklog = records.values.sumOf { candidate ->
                    max(0.0, (candidate.targetCount - candidate.progress).toDouble())
                }.toFloat()
                var remainingAdvance = advanceSmoothReveal(
                    current = 0f,
                    target = totalBacklog,
                    elapsedSeconds = elapsedSeconds,
                    totalBacklog = totalBacklog,
                )
                for (record in records.values) {
                    if (remainingAdvance <= 0f) break
                    if (record.node == null || record.layoutResult == null) continue
                    val pending = record.targetCount - record.progress
                    if (pending <= 0f) continue
                    val advance = remainingAdvance.coerceAtMost(pending)
                    record.progress = (record.progress + advance).coerceAtMost(record.targetCount)
                    remainingAdvance -= advance
                    record.node?.onRevealDataChanged()
                }
                updateDrainedState()
            }
        }
    }

    private fun updateRecord(
        record: RevealRecord,
        text: String,
        layoutResult: TextLayoutResult,
        atomicSpans: List<RevealAtomicSpan>,
    ) {
        val spansChanged = atomicSpans != record.atomicSpans
        if (text != record.text || spansChanged) {
            val oldFullIndex = floor(record.progress).toInt().coerceIn(0, record.boundaries.lastIndex)
            val oldCharOffset = record.boundaries[oldFullIndex]
            val oldFraction = (record.progress - oldFullIndex).coerceIn(0f, 1f)

            record.boundaries = if (atomicSpans.isEmpty() && record.atomicSpans.isEmpty()) {
                updateGraphemeBoundaries(record.text, record.boundaries, text)
            } else {
                graphemeBoundariesWithAtomicSpans(text, atomicSpans)
            }
            record.text = text
            record.atomicSpans = atomicSpans
            record.targetCount = record.boundaries.lastIndex.toFloat()
            record.progress = if (spansChanged) {
                mapProgressAcrossAtomicChange(record.boundaries, oldCharOffset, oldFraction)
            } else {
                record.progress.coerceAtMost(record.targetCount)
            }
        }
        if (record.layoutResult !== layoutResult) record.layoutResult = layoutResult
        if (animationsPaused || record.node == null) completeRecord(record)
        updateDrainedState()
        record.node?.onRevealDataChanged()
    }

    private fun completeRecord(record: RevealRecord) {
        record.progress = record.targetCount
        record.node?.onRevealDataChanged()
    }

    private fun firstPendingRecord(): RevealRecord? = records.values.firstOrNull { record ->
        record.progress < record.targetCount && record.node != null && record.layoutResult != null
    }

    private fun updateDrainedState() {
        drainedState.value = records.values.none { it.progress < it.targetCount }
    }
}

@Stable
internal class SmoothTextRevealState(
    val key: RevealBlockKey,
    private val coordinator: SmoothTextRevealCoordinator,
) {
    private var node: SmoothTextRevealNode? = null
    private var text: String? = null
    private var layoutResult: TextLayoutResult? = null
    private var atomicSpans: List<RevealAtomicSpan> = emptyList()

    fun onTextLayout(
        text: String,
        layoutResult: TextLayoutResult,
        atomicSpans: List<RevealAtomicSpan> = emptyList(),
    ) {
        this.text = text
        this.layoutResult = layoutResult
        this.atomicSpans = atomicSpans
        coordinator.updateLayout(key, node, text, layoutResult, atomicSpans)
    }

    internal fun attach(node: SmoothTextRevealNode) {
        this.node = node
        coordinator.attach(key, node, text, layoutResult, atomicSpans)
    }

    internal fun detach(node: SmoothTextRevealNode) {
        if (this.node === node) this.node = null
        coordinator.detach(key, node)
    }

    internal fun drawSnapshot(): RevealDrawSnapshot? = coordinator.drawSnapshot(key)
}

@Composable
internal fun rememberSmoothTextRevealState(
    key: RevealBlockKey,
    coordinator: SmoothTextRevealCoordinator,
): SmoothTextRevealState = remember(key, coordinator) { SmoothTextRevealState(key, coordinator) }

internal class RevealDrawSnapshot(private val record: RevealRecord) {
    val layoutResult: TextLayoutResult get() = checkNotNull(record.layoutResult)
    val boundaries: IntArray get() = record.boundaries
    val progress: Float get() = record.progress
}

internal class RevealRecord(val key: RevealBlockKey) {
    val drawSnapshot = RevealDrawSnapshot(this)
    var node: SmoothTextRevealNode? = null
    var text: String = ""
    var layoutResult: TextLayoutResult? = null
    var atomicSpans: List<RevealAtomicSpan> = emptyList()
    var boundaries: IntArray = intArrayOf(0)
    var progress: Float = 0f
    var targetCount: Float = 0f
}
