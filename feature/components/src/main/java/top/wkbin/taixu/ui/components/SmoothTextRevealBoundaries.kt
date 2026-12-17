package top.wkbin.taixu.ui.components

import androidx.compose.runtime.Immutable
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.max

@Immutable
internal data class RevealAtomicSpan(val start: Int, val end: Int)

internal fun graphemeBoundaries(text: String): IntArray {
    if (text.isEmpty()) return intArrayOf(0)
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    val result = ArrayList<Int>(text.length + 1)
    var boundary = iterator.first()
    while (boundary != BreakIterator.DONE) {
        result += boundary
        boundary = iterator.next()
    }
    if (result.lastOrNull() != text.length) result += text.length
    return result.toIntArray()
}

internal fun graphemeBoundariesWithAtomicSpans(
    text: String,
    atomicSpans: List<RevealAtomicSpan>,
): IntArray {
    if (atomicSpans.isEmpty() || text.isEmpty()) return graphemeBoundaries(text)
    val validSpans = atomicSpans
        .mapNotNull { span ->
            val s = span.start.coerceIn(0, text.length)
            val e = span.end.coerceIn(0, text.length)
            if (s < e) RevealAtomicSpan(s, e) else null
        }
        .sortedBy { it.start }
    if (validSpans.isEmpty()) return graphemeBoundaries(text)

    val raw = graphemeBoundaries(text)
    val points = sortedSetOf<Int>()
    for (boundary in raw) {
        val insideSpan = validSpans.any { span -> boundary > span.start && boundary < span.end }
        if (!insideSpan) points += boundary
    }
    for (span in validSpans) {
        points += span.start
        points += span.end
    }
    return points.toIntArray()
}

internal fun mapProgressAcrossAtomicChange(
    newBoundaries: IntArray,
    oldCharOffset: Int,
    oldFraction: Float,
): Float {
    val targetCount = newBoundaries.lastIndex.toFloat()
    if (targetCount <= 0f || oldCharOffset <= 0) {
        return oldFraction.coerceIn(0f, targetCount.coerceAtLeast(0f))
    }
    val mappedIndex = newBoundaries.indexOfFirst { it >= oldCharOffset }
    if (mappedIndex < 0) return targetCount
    return if (newBoundaries[mappedIndex] == oldCharOffset) {
        (mappedIndex + oldFraction).coerceAtMost(targetCount)
    } else {
        mappedIndex.toFloat().coerceAtMost(targetCount)
    }
}

/**
 * 为只追加文本增量维护字素边界，只重算最后一个旧字素和新增后缀。
 */
internal fun updateGraphemeBoundaries(
    previousText: String,
    previousBoundaries: IntArray,
    text: String,
): IntArray {
    if (
        previousText.isEmpty() ||
        !text.startsWith(previousText) ||
        previousBoundaries.isEmpty() ||
        previousBoundaries.first() != 0 ||
        previousBoundaries.last() != previousText.length
    ) {
        return graphemeBoundaries(text)
    }
    if (text == previousText) return previousBoundaries

    val restartBoundaryIndex = (previousBoundaries.lastIndex - 1).coerceAtLeast(0)
    val restartOffset = previousBoundaries[restartBoundaryIndex]
    val suffixBoundaries = graphemeBoundaries(text.substring(restartOffset))
    return IntArray(restartBoundaryIndex + suffixBoundaries.size).also { merged ->
        for (index in 0 until restartBoundaryIndex) {
            merged[index] = previousBoundaries[index]
        }
        suffixBoundaries.forEachIndexed { index, boundary ->
            merged[restartBoundaryIndex + index] = restartOffset + boundary
        }
    }
}

internal fun smoothRevealSpeed(totalBacklog: Float): Float =
    max(BASE_REVEAL_GRAPHEMES_PER_SECOND, totalBacklog / TARGET_CATCH_UP_SECONDS)

internal fun advanceSmoothReveal(
    current: Float,
    target: Float,
    elapsedSeconds: Float,
    totalBacklog: Float,
): Float {
    if (current >= target) return target
    val advance = (smoothRevealSpeed(totalBacklog) * elapsedSeconds).coerceAtLeast(0f)
    return (current + advance).coerceAtMost(target)
}

internal const val NANOS_PER_SECOND = 1_000_000_000f
internal const val MAX_FRAME_DELTA_SECONDS = 0.05f
private const val BASE_REVEAL_GRAPHEMES_PER_SECOND = 36f
private const val TARGET_CATCH_UP_SECONDS = 0.20f
