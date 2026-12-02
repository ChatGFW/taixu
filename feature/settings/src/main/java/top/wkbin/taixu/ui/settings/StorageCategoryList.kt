package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.StorageCategory
import top.wkbin.taixu.runtime.StorageEntry
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeExpandChevron
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text

/**
 * 分类明细：分类头与每个条目都是独立 lazy item，按 [PreferenceSurface] 首末段拼成一张卡，
 * 展开大分类时不会一次性组合全部行。条目按二级分组（发行版 / 项目）插入分组标题。
 */
internal fun LazyListScope.storageCategoryItems(
    categories: List<StorageCategory>,
    totalBytes: Long,
    expanded: Set<String>,
    cleaningAction: String?,
    onToggle: (String) -> Unit,
    onCleanCategory: (StorageCategory) -> Unit,
    onEntry: (StorageCategory, StorageEntry) -> Unit,
) {
    categories.forEach { category ->
        val isExpanded = category.id in expanded
        item(key = "cat_${category.id}") {
            StorageCategoryHeader(category, totalBytes, isExpanded, cleaningAction, { onToggle(category.id) }) { onCleanCategory(category) }
        }
        if (!isExpanded) return@forEach
        val groups = category.entries.groupBy { it.group }
        val showGroups = groups.size > 1
        val rows = buildList<Pair<String, Any>> {
            groups.entries.sortedByDescending { g -> g.value.sumOf { it.bytes } }.forEach { (group, entries) ->
                if (showGroups) add("grp_${category.id}_$group" to (group to entries.sumOf { it.bytes }))
                entries.forEach { add("ent_${it.id}" to it) }
            }
        }
        val categoryBytes = category.entries.sumOf { it.bytes }
        rows.forEachIndexed { index, (key, row) ->
            val last = index == rows.lastIndex
            item(key = key) {
                when (row) {
                    is StorageEntry -> StorageEntryRow(category, row, categoryBytes, last, cleaningAction) { onEntry(category, row) }
                    is Pair<*, *> -> PreferenceSurface(first = false, last = last) {
                        StorageGroupTitle(row.first as String, row.second as Long, categoryBytes)
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageCategoryHeader(
    category: StorageCategory,
    totalBytes: Long,
    expanded: Boolean,
    cleaningAction: String?,
    onToggle: () -> Unit,
    onClean: () -> Unit,
) = PreferenceSurface(first = true, last = !expanded, onClick = onToggle) {
    val color = storageCategoryColor(category.id)
    val bytes = category.entries.sumOf { it.bytes }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon = storageCategoryIcon(category.id), color = color, size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(category.name, style = RuntimeTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(category.description, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatStorageSize(bytes), style = RuntimeTheme.typography.titleMedium, maxLines = 1)
                Text(formatStorageShare(bytes, totalBytes), style = RuntimeTheme.typography.labelSmall, color = color, maxLines = 1)
            }
            RuntimeExpandChevron(expanded = expanded, modifier = Modifier.size(18.dp), tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                vertical = true)
        }
        Spacer(Modifier.height(10.dp))
        ShareBar(bytes.toFloat() / totalBytes.coerceAtLeast(1L), color, 6)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${category.entries.size} 项 · ${formatStorageCount(category.entries.sumOf { it.fileCount })} 个文件",
                Modifier.weight(1f), style = RuntimeTheme.typography.labelMedium, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (category.reclaimableBytes > 0) {
                RuntimeFilledTonalButton(onClick = onClean, enabled = cleaningAction == null,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    if (cleaningAction == "category_${category.id}") RuntimeCircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    else Text("清理 ${formatStorageSize(category.reclaimableBytes)}", style = RuntimeTheme.typography.labelMedium, maxLines = 1)
                }
            } else {
                StorageRiskPill(category.riskLevel)
            }
        }
    }
}

@Composable
private fun StorageGroupTitle(group: String, bytes: Long, categoryBytes: Long) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(group, Modifier.weight(1f), style = RuntimeTheme.typography.labelLarge, color = RuntimeTheme.colorScheme.primary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${formatStorageSize(bytes)} · ${formatStorageShare(bytes, categoryBytes)}", style = RuntimeTheme.typography.labelSmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun StorageEntryRow(
    category: StorageCategory,
    entry: StorageEntry,
    categoryBytes: Long,
    last: Boolean,
    cleaningAction: String?,
    onClick: () -> Unit,
) = PreferenceSurface(first = false, last = last, onClick = onClick) {
    val accent = storageRiskStyle(entry.riskLevel).accent
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = if (last) 16.dp else 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StorageDot(if (entry.cleanable) accent else storageCategoryColor(category.id).copy(alpha = 0.6f), 8.dp)
            Spacer(Modifier.width(8.dp))
            Text(entry.name, Modifier.weight(1f), style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            if (cleaningAction == "entry_${entry.id}") RuntimeCircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            else Text(formatStorageSize(entry.bytes), style = RuntimeTheme.typography.bodyMedium, maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        ShareBar(entry.bytes.toFloat() / categoryBytes.coerceAtLeast(1L), storageCategoryColor(category.id), 4,
            reclaimFraction = entry.reclaimableBytes.toFloat() / categoryBytes.coerceAtLeast(1L), reclaimColor = accent)
        Spacer(Modifier.height(6.dp))
        val parts = buildList {
            add("${formatStorageCount(entry.fileCount)} 个文件")
            if (entry.newestModified > 0) add("更新于 ${formatStorageAge(entry.newestModified)}")
            add(formatStorageShare(entry.bytes, categoryBytes))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(parts.joinToString(" · "), Modifier.weight(1f), style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (entry.reclaimableBytes > 0) Text("可释放 ${formatStorageSize(entry.reclaimableBytes)}",
                style = RuntimeTheme.typography.labelSmall, color = semanticColors().success, maxLines = 1)
        }
    }
}

/** 细比例条；可叠加可释放部分（从左侧起绘，颜色为风险色）。 */
@Composable
internal fun ShareBar(fraction: Float, color: Color, heightDp: Int, reclaimFraction: Float = 0f, reclaimColor: Color = color) {
    val track = RuntimeTheme.colorScheme.surfaceContainerHighest
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(track, cornerRadius = radius)
        val w = size.width * fraction.coerceIn(0f, 1f)
        if (w > 0f) drawRoundRect(color.copy(alpha = 0.75f), size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = radius)
        val r = size.width * reclaimFraction.coerceIn(0f, fraction.coerceIn(0f, 1f))
        if (r > 0f) drawRoundRect(reclaimColor, size = Size(r.coerceAtLeast(size.height), size.height), cornerRadius = radius)
    }
}
