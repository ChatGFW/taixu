package top.wkbin.taixu.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.StorageUsage
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text

private val TYPE_PALETTE = mapOf(
    "code" to 2, "archive" to 3, "binary" to 1, "model" to 5, "media" to 6, "document" to 8, "log" to 11, "other" to 0,
)

/** 多维分析：文件类型、发行版、冷热、体积分布与大文件榜。 */
internal fun LazyListScope.storageInsightItems(usage: StorageUsage) {
    val total = usage.totalManagedBytes
    item(key = "ins_types") {
        val palette = semanticColors().categorical
        InsightBarsCard("文件类型构成", "按扩展名归类 · ${formatStorageCount(usage.totalFiles)} 个文件",
            usage.fileTypes.map { InsightBar(it.name, it.bytes, "${formatStorageCount(it.fileCount)} 个",
                palette[(TYPE_PALETTE[it.id] ?: 0) % palette.size]) }, total)
    }
    val groups = usage.categories.filter { it.id != "projects" }.flatMap { it.entries }
        .filter { it.group != "应用" && it.group.isNotBlank() }.groupBy { it.group }
    if (groups.isNotEmpty()) item(key = "ins_distros") {
        val palette = semanticColors().categorical
        val bars = groups.entries.sortedByDescending { g -> g.value.sumOf { it.bytes } }.mapIndexed { index, (group, entries) ->
            InsightBar(group, entries.sumOf { it.bytes }, "${entries.size} 项", palette[(index * 3 + 1) % palette.size])
        }
        InsightBarsCard("按 Linux 发行版", "系统、环境、插件与缓存按发行版汇总", bars, bars.sumOf { it.bytes })
    }
    item(key = "ins_age") {
        val colors = semanticColors()
        val ramp = listOf(colors.success, colors.info, colors.agent, colors.warning, RuntimeTheme.colorScheme.outline)
        ColumnChartCard("冷热分布", "按最后修改时间 · 越右越久未变动",
            usage.ageBuckets.mapIndexed { i, b -> InsightBar(b.name, b.bytes, formatStorageCount(b.fileCount), ramp[i % ramp.size]) },
            usage.scannedAt)
    }
    item(key = "ins_sizes") {
        val primary = RuntimeTheme.colorScheme.primary
        val count = usage.sizeBuckets.size.coerceAtLeast(1)
        ColumnChartCard("单文件体积分布", "柱高为占用，下方为文件数",
            usage.sizeBuckets.mapIndexed { i, b ->
                InsightBar(b.name, b.bytes, "${formatStorageCount(b.fileCount)} 个", primary.copy(alpha = 0.35f + 0.65f * (i + 1) / count))
            }, usage.scannedAt)
    }
    if (usage.largestFiles.isNotEmpty()) {
        item(key = "ins_large_title") { RuntimeSectionTitle("最大的 ${usage.largestFiles.size} 个文件") }
        usage.largestFiles.forEachIndexed { index, file ->
            item(key = "ins_large_$index") {
                PreferenceSurface(first = index == 0, last = index == usage.largestFiles.lastIndex) {
                    LargeFileRow(index + 1, file.displayPath, file.bytes, file.entryName, file.modified,
                        storageCategoryColor(file.categoryId), file.bytes.toFloat() / usage.largestFiles.first().bytes.coerceAtLeast(1L))
                }
            }
        }
    }
}

private data class InsightBar(val label: String, val bytes: Long, val caption: String, val color: Color)

@Composable
private fun InsightBarsCard(title: String, subtitle: String, bars: List<InsightBar>, total: Long) =
    SettingsDetailCard(Modifier.fillMaxWidth()) {
        Text(title, style = RuntimeTheme.typography.titleMedium)
        Text(subtitle, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        AnimatedStackedBar(bars.map { it.color to it.bytes }, bars.hashCode(), RuntimeTheme.colorScheme.surfaceContainerHighest, height = 10)
        val max = bars.maxOfOrNull { it.bytes }?.coerceAtLeast(1L) ?: 1L
        bars.forEach { bar ->
            Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StorageDot(bar.color, 8.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(bar.label, Modifier.weight(1f), style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(bar.caption, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Text(formatStorageSize(bar.bytes), style = RuntimeTheme.typography.bodyMedium, maxLines = 1,
                        modifier = Modifier.widthIn(min = 72.dp), textAlign = TextAlign.End)
                }
                Spacer(Modifier.height(4.dp))
                ShareBar(bar.bytes.toFloat() / max, bar.color, 4)
                Text(formatStorageShare(bar.bytes, total), style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

@Composable
private fun ColumnChartCard(title: String, subtitle: String, bars: List<InsightBar>, animationKey: Any) =
    SettingsDetailCard(Modifier.fillMaxWidth()) {
        Text(title, style = RuntimeTheme.typography.titleMedium)
        Text(subtitle, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
        val max = bars.maxOfOrNull { it.bytes }?.coerceAtLeast(1L) ?: 1L
        val track = RuntimeTheme.colorScheme.surfaceContainerHighest
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            bars.forEach { bar ->
                Text(formatStorageSize(bar.bytes), Modifier.weight(1f), style = RuntimeTheme.typography.labelSmall, maxLines = 1,
                    textAlign = TextAlign.Center, overflow = TextOverflow.Clip)
            }
        }
        key(animationKey) {
            val reveal = remember { Animatable(0f) }
            LaunchedEffect(Unit) { reveal.animateTo(1f, tween(durationMillis = 800, easing = FastOutSlowInEasing)) }
            Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 6.dp).semantics {
                contentDescription = bars.joinToString("；") { "${it.label} ${formatStorageSize(it.bytes)}" }
            }) {
                val slot = size.width / bars.size.coerceAtLeast(1)
                val barWidth = slot * 0.56f
                val radius = CornerRadius(6.dp.toPx())
                bars.forEachIndexed { index, bar ->
                    val x = slot * index + (slot - barWidth) / 2
                    drawRoundRect(track, Offset(x, 0f), Size(barWidth, size.height), radius)
                    val h = size.height * (bar.bytes.toFloat() / max) * reveal.value
                    if (h > 0f) drawRoundRect(bar.color, Offset(x, size.height - h.coerceAtLeast(4.dp.toPx())),
                        Size(barWidth, h.coerceAtLeast(4.dp.toPx())), radius)
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            bars.forEach { bar ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(bar.label, style = RuntimeTheme.typography.labelSmall, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Clip)
                    Text(bar.caption, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Clip)
                }
            }
        }
    }

@Composable
private fun LargeFileRow(rank: Int, path: String, bytes: Long, owner: String, modified: Long, color: Color, fraction: Float) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$rank", style = RuntimeTheme.typography.titleMedium, color = if (rank <= 3) color else RuntimeTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 22.dp), textAlign = TextAlign.Center)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(path.substringAfterLast('/'), style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(path, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.StartEllipsis)
            ShareBar(fraction, color, 3)
            Text("$owner · ${formatStorageAge(modified)}", style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(formatStorageSize(bytes), style = RuntimeTheme.typography.bodyMedium, maxLines = 1)
    }
}
