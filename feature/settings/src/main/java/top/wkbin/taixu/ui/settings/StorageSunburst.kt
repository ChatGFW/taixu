package top.wkbin.taixu.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.hypot
import top.wkbin.taixu.runtime.StorageCategory
import top.wkbin.taixu.runtime.StorageEntry
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Immutable
private data class SunArc(
    val categoryId: String,
    val outer: Boolean,
    val start: Float,
    val sweep: Float,
    val color: Color,
    val bytes: Long,
    val entry: StorageEntry? = null,
    val label: String = "",
)

/** 旭日图：内环为分类、外环为分类下的细项，角度与占用成正比；点击环段聚焦。 */
@Composable
internal fun StorageSunburstCard(
    categories: List<StorageCategory>,
    onEntryClick: (StorageCategory, StorageEntry) -> Unit,
) = SettingsDetailCard(Modifier.fillMaxWidth()) {
    Text("占用旭日图", style = RuntimeTheme.typography.titleMedium)
    Text("内环为分类，外环为其细项 · 点击环段查看", style = RuntimeTheme.typography.bodySmall,
        color = RuntimeTheme.colorScheme.onSurfaceVariant)
    val visible = categories.filter { c -> c.entries.any { it.bytes > 0 } }
    val total = visible.sumOf { c -> c.entries.sumOf { it.bytes } }
    if (total <= 0L) return@SettingsDetailCard
    val arcs = sunArcs(visible, total)
    var selectedCategory by remember(visible.map { it.id }) { mutableStateOf<String?>(null) }
    var selectedArc by remember(visible.map { it.id }) { mutableStateOf<SunArc?>(null) }
    val focus = visible.firstOrNull { it.id == selectedCategory }
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        SunburstCanvas(arcs, selectedCategory) { arc ->
            if (arc == null) { selectedCategory = null; selectedArc = null } else {
                selectedCategory = arc.categoryId
                selectedArc = if (arc.outer && selectedArc != arc) arc else null
            }
        }
        Column(Modifier.widthIn(max = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val bytes = focus?.entries?.sumOf { it.bytes } ?: total
            Text(formatStorageSize(bytes), style = RuntimeTheme.typography.titleLarge, maxLines = 1)
            Text(focus?.name ?: "已管理", style = RuntimeTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = RuntimeTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (focus != null) Text(formatStorageShare(bytes, total), style = RuntimeTheme.typography.labelSmall,
                color = storageCategoryColor(focus.id))
        }
    }
    val arc = selectedArc
    val entry = arc?.entry
    if (arc != null && focus != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StorageDot(arc.color, 12.dp)
            Column(Modifier.weight(1f)) {
                Text(arc.label, style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${formatStorageSize(arc.bytes)} · 占分类 ${formatStorageShare(arc.bytes, focus.entries.sumOf { it.bytes })}",
                    style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (entry != null) RuntimeFilledTonalButton(onClick = { onEntryClick(focus, entry) }) {
                Text(if (entry.cleanable) "清理" else "详情", style = RuntimeTheme.typography.labelMedium, maxLines = 1)
            }
        }
    } else {
        StorageLegend(
            visible.map { c -> Triple(storageCategoryColor(c.id), c.name, formatStorageShare(c.entries.sumOf { it.bytes }, total)) },
            onClick = { index -> selectedCategory = visible[index].id.takeIf { it != selectedCategory }; selectedArc = null },
        )
    }
}

@Composable
private fun sunArcs(categories: List<StorageCategory>, total: Long): List<SunArc> {
    val result = ArrayList<SunArc>()
    var cursor = 0f
    categories.forEach { category ->
        val bytes = category.entries.sumOf { it.bytes }
        val sweep = 360f * bytes / total
        val base = storageCategoryColor(category.id)
        result += SunArc(category.id, false, cursor, sweep, base, bytes, label = category.name)
        val (kept, rest) = mergeTreemapTail(category.entries, { it.bytes }, maxItems = 10, minShare = 0.03)
        var inner = cursor
        kept.forEachIndexed { index, entry ->
            val s = 360f * entry.bytes / total
            result += SunArc(category.id, true, inner, s, storageEntryShade(base, index, kept.size + 1), entry.bytes, entry, entry.name)
            inner += s
        }
        if (rest > 0) result += SunArc(category.id, true, inner, 360f * rest / total,
            storageEntryShade(base, kept.size, kept.size + 1).copy(alpha = 0.55f), rest, label = "其他细项")
        cursor += sweep
    }
    return result
}

@Composable
private fun SunburstCanvas(arcs: List<SunArc>, selectedCategory: String?, onSelect: (SunArc?) -> Unit) {
    val track = RuntimeTheme.colorScheme.surfaceContainerHighest
    key(arcs.size, arcs.firstOrNull()?.sweep) {
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) { reveal.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing)) }
        Canvas(
            Modifier.size(260.dp)
                .semantics { contentDescription = arcs.filter { !it.outer }.joinToString("；") { "${it.label} ${formatStorageSize(it.bytes)}" } }
                .pointerInput(arcs) {
                    detectTapGestures { offset ->
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val radius = hypot(offset.x - c.x, offset.y - c.y) / (size.width / 2f)
                        val angle = ((Math.toDegrees(atan2((offset.y - c.y).toDouble(), (offset.x - c.x).toDouble())) + 450.0) % 360.0).toFloat()
                        val outer = when (radius) { in RING_INNER..RING_MID -> false; in RING_MID..RING_OUTER -> true; else -> null }
                        onSelect(outer?.let { o -> arcs.firstOrNull { it.outer == o && angle >= it.start && angle < it.start + it.sweep } })
                    }
                },
        ) {
            val half = size.minDimension / 2f
            val gapDeg = 0.8f
            val limit = 360f * reveal.value
            fun ring(from: Float, to: Float, start: Float, sweep: Float, color: Color) {
                val mid = half * (from + to) / 2f
                val width = half * (to - from)
                drawArc(color, -90f + start, sweep, useCenter = false, topLeft = Offset(center.x - mid, center.y - mid),
                    size = Size(mid * 2, mid * 2), style = Stroke(width))
            }
            ring(RING_INNER, RING_OUTER, 0f, 360f, track.copy(alpha = 0.35f))
            arcs.forEach { arc ->
                if (arc.start >= limit) return@forEach
                val sweep = (minOf(arc.sweep, limit - arc.start) - gapDeg).coerceAtLeast(0.15f)
                val active = selectedCategory == null || selectedCategory == arc.categoryId
                val color = arc.color.copy(alpha = arc.color.alpha * if (active) 1f else 0.3f)
                val bump = if (selectedCategory == arc.categoryId) 0.04f else 0f
                if (arc.outer) ring(RING_MID + 0.02f, RING_OUTER + bump, arc.start + gapDeg / 2, sweep, color)
                else ring(RING_INNER, RING_MID - 0.02f + bump / 2, arc.start + gapDeg / 2, sweep, color)
            }
        }
    }
}

private const val RING_INNER = 0.52f
private const val RING_MID = 0.78f
private const val RING_OUTER = 0.94f

/** 色块图例：颜色 + 名称 + 占比，可选点击。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageLegend(items: List<Triple<Color, String, String>>, onClick: ((Int) -> Unit)? = null) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEachIndexed { index, (color, label, share) ->
            val base = Modifier.squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHighest, 8.dp)
            Row(
                (if (onClick != null) base.clickable { onClick(index) } else base).padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StorageDot(color, 8.dp)
                Text(label, style = RuntimeTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp))
                Text(share, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
