package top.wkbin.taixu.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.StorageCategory
import top.wkbin.taixu.runtime.StorageEntry
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

@Immutable
private data class TreemapBlock(
    val key: String,
    val label: String,
    val caption: String,
    val bytes: Long,
    val color: Color,
    val category: StorageCategory? = null,
    val entry: StorageEntry? = null,
)

/** 可下钻的存储树图：顶层按分类划分面积，点击分类展开其条目，点击条目查看详情。 */
@Composable
internal fun StorageTreemapCard(
    categories: List<StorageCategory>,
    focusCategoryId: String?,
    onFocus: (String?) -> Unit,
    onEntryClick: (StorageCategory, StorageEntry) -> Unit,
) = SettingsDetailCard(Modifier.fillMaxWidth()) {
    val focused = categories.firstOrNull { it.id == focusCategoryId }
    val total = categories.sumOf { c -> c.entries.sumOf { it.bytes } }
    val blocks = treemapBlocks(categories, focused)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(focused?.name ?: "存储树图", style = RuntimeTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (focused == null) "面积代表占用 · 点击方块下钻到细项" else "全部 › ${focused.name} · ${formatStorageSize(focused.entries.sumOf { it.bytes })}",
                style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (focused != null) RuntimeTextButton(onClick = { onFocus(null) }) {
            Text("返回上级", style = RuntimeTheme.typography.labelMedium, maxLines = 1)
        }
    }
    if (blocks.isEmpty()) {
        Text("当前筛选下没有可展示的数据", Modifier.padding(vertical = 24.dp), style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant)
        return@SettingsDetailCard
    }
    var selectedKey by remember(focused?.id) { mutableStateOf<String?>(null) }
    val selected = blocks.firstOrNull { it.key == selectedKey }
    TreemapCanvas(
        blocks = blocks,
        levelKey = focused?.id ?: "root",
        selectedKey = selectedKey,
        onTap = { block ->
            when {
                block.category != null && focused == null -> onFocus(block.category.id)
                else -> selectedKey = if (selectedKey == block.key) null else block.key
            }
        },
        modifier = Modifier.fillMaxWidth().height(300.dp).padding(top = 12.dp),
    )
    val scopeTotal = focused?.entries?.sumOf { it.bytes } ?: total
    if (selected != null) {
        TreemapSelection(selected, scopeTotal) { entry -> focused?.let { onEntryClick(it, entry) } }
    } else {
        StorageLegend(blocks.map { Triple(it.color, it.label, formatStorageShare(it.bytes, scopeTotal)) })
    }
}

@Composable
private fun treemapBlocks(categories: List<StorageCategory>, focused: StorageCategory?): List<TreemapBlock> {
    if (focused == null) {
        return categories.filter { c -> c.entries.any { it.bytes > 0 } }.map { category ->
            val bytes = category.entries.sumOf { it.bytes }
            TreemapBlock(category.id, category.name, formatStorageSize(bytes), bytes, storageCategoryColor(category.id), category = category)
        }
    }
    val base = storageCategoryColor(focused.id)
    val multiGroup = focused.entries.map { it.group }.distinct().size > 1
    val (kept, rest) = mergeTreemapTail(focused.entries, { it.bytes })
    val blocks = kept.mapIndexed { index, entry ->
        val caption = if (multiGroup) "${entry.group} · ${formatStorageSize(entry.bytes)}" else formatStorageSize(entry.bytes)
        TreemapBlock(entry.id, entry.name, caption, entry.bytes, storageEntryShade(base, index, kept.size + 1), entry = entry)
    }
    return if (rest > 0) {
        val count = focused.entries.count { it.bytes > 0 } - kept.size
        blocks + TreemapBlock(TREEMAP_OTHERS_KEY, "其他 $count 项", formatStorageSize(rest), rest,
            RuntimeTheme.colorScheme.surfaceContainerHighest)
    } else blocks
}

@Composable
private fun TreemapCanvas(
    blocks: List<TreemapBlock>,
    levelKey: String,
    selectedKey: String?,
    onTap: (TreemapBlock) -> Unit,
    modifier: Modifier,
) = BoxWithConstraints(modifier.semantics {
    contentDescription = blocks.joinToString("；") { "${it.label} ${it.caption}" }
}) {
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()
    val tiles = remember(blocks, width, height) { squarifyTreemap(blocks.map { it.key to it.bytes }, width, height) }
    val byKey = remember(blocks) { blocks.associateBy { it.key } }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val titleStyle = RuntimeTheme.typography.labelMedium
    val captionStyle = RuntimeTheme.typography.labelSmall
    val labels = remember(tiles, byKey, titleStyle, captionStyle, density) {
        val pad = with(density) { 6.dp.toPx() }
        val minW = with(density) { 48.dp.toPx() }
        val minH = with(density) { 28.dp.toPx() }
        tiles.associate { tile ->
            val block = byKey.getValue(tile.key)
            val maxWidth = (tile.width - pad * 2).toInt()
            if (tile.width < minW || tile.height < minH || maxWidth <= 0) return@associate tile.key to emptyList<TextLayoutResult>()
            val color = block.color.readableOn()
            fun line(text: String, style: androidx.compose.ui.text.TextStyle) = measurer.measure(
                text, style.copy(color = color), overflow = TextOverflow.Ellipsis, maxLines = 1,
                constraints = Constraints(maxWidth = maxWidth),
            )
            val title = line(block.label, titleStyle)
            val lines = if (tile.height > title.size.height * 2 + pad * 2) listOf(title, line(block.caption, captionStyle)) else listOf(title)
            tile.key to lines
        }
    }
    val tap by rememberUpdatedState(onTap)
    val outline = RuntimeTheme.colorScheme.onSurface
    key(levelKey) {
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) { reveal.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing)) }
        Canvas(
            Modifier.fillMaxSize().pointerInput(tiles) {
                detectTapGestures { offset ->
                    tiles.firstOrNull { it.contains(offset.x, offset.y) }?.let { tile -> byKey[tile.key]?.let(tap) }
                }
            },
        ) {
            val gap = 1.5.dp.toPx()
            val radius = CornerRadius(6.dp.toPx())
            val pad = 6.dp.toPx()
            val stagger = 0.035f
            val progress = reveal.value * (1f + stagger * tiles.size)
            tiles.forEachIndexed { index, tile ->
                val block = byKey[tile.key] ?: return@forEachIndexed
                val p = (progress - index * stagger).coerceIn(0f, 1f)
                if (p <= 0f) return@forEachIndexed
                val fullW = (tile.width - gap * 2).coerceAtLeast(0f)
                val fullH = (tile.height - gap * 2).coerceAtLeast(0f)
                val w = fullW * (0.7f + 0.3f * p)
                val h = fullH * (0.7f + 0.3f * p)
                val topLeft = Offset(tile.left + gap + (fullW - w) / 2, tile.top + gap + (fullH - h) / 2)
                val dimmed = selectedKey != null && selectedKey != tile.key
                drawRoundRect(block.color.copy(alpha = p * if (dimmed) 0.45f else 1f), topLeft, Size(w, h), radius)
                if (selectedKey == tile.key) {
                    drawRoundRect(outline, topLeft, Size(w, h), radius, style = Stroke(2.dp.toPx()))
                }
                if (p > 0.85f) {
                    var y = tile.top + gap + pad
                    labels[tile.key].orEmpty().forEach { layout ->
                        if (y + layout.size.height <= tile.bottom - gap) {
                            drawText(layout, topLeft = Offset(tile.left + gap + pad, y), alpha = if (dimmed) 0.6f else 1f)
                        }
                        y += layout.size.height
                    }
                }
            }
        }
    }
}

@Composable
private fun TreemapSelection(block: TreemapBlock, scopeTotal: Long, onDetail: (StorageEntry) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StorageDot(block.color, 12.dp)
        Column(Modifier.weight(1f)) {
            Text(block.label, style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val entry = block.entry
            val extra = entry?.let { " · ${formatStorageCount(it.fileCount)} 个文件" }.orEmpty()
            Text("${formatStorageSize(block.bytes)} · 占 ${formatStorageShare(block.bytes, scopeTotal)}$extra",
                style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        block.entry?.let { entry ->
            RuntimeFilledTonalButton(onClick = { onDetail(entry) }) {
                Text(if (entry.cleanable) "清理" else "详情", style = RuntimeTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}
