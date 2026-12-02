package top.wkbin.taixu.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.runtime.StorageUsage
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

/** 顶部存储驾驶舱：管理总量、设备容量条、分类占比条与关键指标。 */
@Composable
internal fun StorageDashboardCard(usage: StorageUsage) = SettingsDetailCard(Modifier.fillMaxWidth()) {
    val managed = usage.totalManagedBytes
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text("太墟已管理", style = RuntimeTheme.typography.labelMedium, color = RuntimeTheme.colorScheme.onSurfaceVariant)
            Text(formatStorageSize(managed), style = RuntimeTheme.typography.headlineLarge, color = RuntimeTheme.colorScheme.primary, maxLines = 1)
        }
        if (usage.deviceTotalBytes > 0) Text(
            "占设备 ${formatStorageShare(managed, usage.deviceTotalBytes)}",
            style = RuntimeTheme.typography.labelMedium, color = RuntimeTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
    Text(
        "扫描于 ${SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(usage.scannedAt))} · 按文件逻辑大小统计，不含 APK",
        style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
    )
    if (usage.deviceTotalBytes > 0) {
        val other = (usage.deviceTotalBytes - usage.availableBytes - managed).coerceAtLeast(0L)
        val segments = listOf(
            Triple(RuntimeTheme.colorScheme.primary, "太墟", managed),
            Triple(RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f), "其他应用与系统", other),
            Triple(RuntimeTheme.colorScheme.surfaceContainerHighest, "可用", usage.availableBytes),
        )
        StorageSectionLabel("设备存储 · 共 ${formatStorageSize(usage.deviceTotalBytes)}")
        AnimatedStackedBar(segments.map { it.first to it.third }, usage.scannedAt, track = RuntimeTheme.colorScheme.surfaceContainerHighest)
        StorageLegend(segments.map { (color, label, bytes) -> Triple(color, label, formatStorageSize(bytes)) })
    }
    val categories = usage.categories.filter { it.bytes > 0 }
    if (categories.isNotEmpty()) {
        StorageSectionLabel("分类占比 · ${categories.size} 类")
        AnimatedStackedBar(categories.map { storageCategoryColor(it.id) to it.bytes }, usage.scannedAt,
            track = RuntimeTheme.colorScheme.surfaceContainerHighest)
        StorageLegend(categories.map { Triple(storageCategoryColor(it.id), it.name, formatStorageShare(it.bytes, managed)) })
    }
    Spacer(Modifier.height(12.dp))
    val largest = usage.largestFiles.firstOrNull()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("可释放", formatStorageSize(usage.totalReclaimableBytes), semanticColors().success, Modifier.weight(1f))
        StatTile("文件 / 目录", "${formatStorageCount(usage.totalFiles)} / ${formatStorageCount(usage.totalDirectories)}", null, Modifier.weight(1f))
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("最大单文件", largest?.let { formatStorageSize(it.bytes) } ?: "—", null, Modifier.weight(1f))
        StatTile("设备可用", formatStorageSize(usage.availableBytes), null, Modifier.weight(1f),
            caption = "扫描耗时 ${formatDuration(usage.scanDurationMs)}")
    }
}

@Composable
internal fun StorageSectionLabel(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 8.dp), style = RuntimeTheme.typography.labelMedium,
        color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun StatTile(label: String, value: String, accent: Color?, modifier: Modifier, caption: String? = null) {
    Column(
        modifier.squircleBackground(RuntimeTheme.colorScheme.surfaceContainerHighest, 12.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, style = RuntimeTheme.typography.titleMedium, color = accent ?: RuntimeTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        caption?.let {
            Text(it, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 分段占比条：扫描结果变化时自左向右生长，进度只在 draw 阶段读取。 */
@Composable
internal fun AnimatedStackedBar(segments: List<Pair<Color, Long>>, animationKey: Any, track: Color, height: Int = 14) {
    val total = segments.sumOf { it.second }.coerceAtLeast(1L)
    key(animationKey) {
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) { reveal.animateTo(1f, tween(durationMillis = 800, easing = FastOutSlowInEasing)) }
        Canvas(
            Modifier.fillMaxWidth().height(height.dp).semantics {
                contentDescription = segments.joinToString("；") { "${formatStorageShare(it.second, total)}" }
            },
        ) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(track, cornerRadius = radius)
            val gap = 2.dp.toPx()
            val limit = size.width * reveal.value
            var x = 0f
            segments.forEach { (color, bytes) ->
                if (bytes <= 0L) return@forEach
                val w = (size.width * bytes / total).coerceAtLeast(3.dp.toPx())
                val end = minOf(x + w, limit, size.width)
                if (end - x > gap) drawRoundRect(color, Offset(x, 0f), Size(end - x - gap, size.height), radius)
                x += w
            }
        }
    }
}

/** 一键释放建议：过期日志 / 依赖下载缓存 / 已识别项目缓存。 */
@Composable
internal fun StorageCleanupCard(
    safeBytes: Long,
    dependencyBytes: Long,
    projectBytes: Long,
    cleaningAction: String?,
    onQuickSafe: () -> Unit,
    onDependencies: () -> Unit,
    onProjects: () -> Unit,
) = SettingsDetailCard(Modifier.fillMaxWidth()) {
    val total = safeBytes + dependencyBytes + projectBytes
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("释放空间建议", style = RuntimeTheme.typography.titleMedium)
            Text("只处理超过 7 天且扫描后未改变的已识别文件", style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant)
        }
        Text(formatStorageSize(total), style = RuntimeTheme.typography.titleLarge, color = semanticColors().success, maxLines = 1)
    }
    if (total > 0) {
        Spacer(Modifier.height(10.dp))
        AnimatedStackedBar(
            listOf(semanticColors().success to safeBytes, semanticColors().warning to dependencyBytes, semanticColors().info to projectBytes),
            total, RuntimeTheme.colorScheme.surfaceContainerHighest, height = 8,
        )
    }
    val semantic = semanticColors()
    CleanupRow(RuntimeIconName.Logs, semantic.success, "过期归档日志", "当前日志保留 · 零风险", safeBytes,
        cleaningAction == "quick_safe", cleaningAction == null, onQuickSafe)
    CleanupRow(RuntimeIconName.Download, semantic.warning, "依赖下载缓存", "Gradle / Pip / NPM / Cargo / Go / APT · 需重新下载",
        dependencyBytes, cleaningAction == "dependency_caches", cleaningAction == null, onDependencies)
    CleanupRow(RuntimeIconName.Code, semantic.info, "项目构建缓存", ".gradle / .dart_tool · 下次构建重新生成", projectBytes,
        cleaningAction == "all_project_builds", cleaningAction == null, onProjects)
}

@Composable
private fun CleanupRow(
    icon: RuntimeIconName, color: Color, title: String, subtitle: String, bytes: Long,
    running: Boolean, enabled: Boolean, onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon = icon, color = color, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        RuntimeFilledTonalButton(
            onClick = onClick, enabled = enabled && bytes > 0,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        ) {
            if (running) RuntimeCircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            else Text(if (bytes > 0) formatStorageSize(bytes) else "无", style = RuntimeTheme.typography.labelMedium, maxLines = 1)
        }
    }
}
