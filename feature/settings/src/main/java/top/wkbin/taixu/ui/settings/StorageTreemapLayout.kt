package top.wkbin.taixu.ui.settings

import androidx.compose.runtime.Immutable
import kotlin.math.max
import kotlin.math.min

@Immutable
internal data class TreemapTile(
    val key: String,
    val weight: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

/**
 * Squarified treemap（Bruls, Huijsing, van Wijk 2000）：按权重降序贪心成行，
 * 使每行矩形的最差长宽比最小。纯函数，便于单测与在 draw 之外缓存。
 */
internal fun squarifyTreemap(items: List<Pair<String, Long>>, width: Float, height: Float): List<TreemapTile> {
    if (width <= 0f || height <= 0f) return emptyList()
    val sorted = items.filter { it.second > 0L }.sortedByDescending { it.second }
    val total = sorted.sumOf { it.second }.toDouble()
    if (total <= 0.0) return emptyList()
    val scale = width.toDouble() * height / total
    data class Item(val key: String, val weight: Long, val area: Double)
    val pending = ArrayDeque(sorted.map { Item(it.first, it.second, it.second * scale) })
    val result = ArrayList<TreemapTile>(sorted.size)
    var x = 0.0
    var y = 0.0
    var w = width.toDouble()
    var h = height.toDouble()
    val row = ArrayList<Item>()

    fun worst(areas: List<Item>, side: Double): Double {
        if (areas.isEmpty() || side <= 0.0) return Double.MAX_VALUE
        val sum = areas.sumOf { it.area }
        val maxArea = areas.maxOf { it.area }
        val minArea = areas.minOf { it.area }
        if (minArea <= 0.0 || sum <= 0.0) return Double.MAX_VALUE
        val side2 = side * side
        return max(side2 * maxArea / (sum * sum), (sum * sum) / (side2 * minArea))
    }

    fun layoutRow() {
        if (row.isEmpty()) return
        val sum = row.sumOf { it.area }
        if (w >= h) {
            val colWidth = if (h > 0.0) sum / h else 0.0
            var cy = y
            row.forEachIndexed { index, item ->
                val ih = if (index == row.lastIndex) y + h - cy else if (colWidth > 0.0) item.area / colWidth else 0.0
                result += TreemapTile(item.key, item.weight, x.toFloat(), cy.toFloat(), (x + colWidth).toFloat(), (cy + ih).toFloat())
                cy += ih
            }
            x += colWidth
            w = max(0.0, w - colWidth)
        } else {
            val rowHeight = if (w > 0.0) sum / w else 0.0
            var cx = x
            row.forEachIndexed { index, item ->
                val iw = if (index == row.lastIndex) x + w - cx else if (rowHeight > 0.0) item.area / rowHeight else 0.0
                result += TreemapTile(item.key, item.weight, cx.toFloat(), y.toFloat(), (cx + iw).toFloat(), (y + rowHeight).toFloat())
                cx += iw
            }
            y += rowHeight
            h = max(0.0, h - rowHeight)
        }
        row.clear()
    }

    while (pending.isNotEmpty()) {
        val side = min(w, h)
        val next = pending.first()
        if (row.isEmpty() || worst(row + next, side) <= worst(row, side)) {
            row += pending.removeFirst()
        } else {
            layoutRow()
        }
    }
    layoutRow()
    return result
}

/** 尾部小块合并为「其他」，避免出现无法点击、无法辨认的碎片。 */
internal fun <T> mergeTreemapTail(
    items: List<T>,
    weight: (T) -> Long,
    maxItems: Int = 18,
    minShare: Double = 0.006,
): Pair<List<T>, Long> {
    val sorted = items.filter { weight(it) > 0L }.sortedByDescending(weight)
    val total = sorted.sumOf(weight).coerceAtLeast(1L)
    val kept = sorted.filterIndexed { index, item -> index < maxItems && weight(item).toDouble() / total >= minShare }
    val rest = sorted.drop(kept.size).sumOf(weight)
    return kept to rest
}

internal const val TREEMAP_OTHERS_KEY = "__others__"
