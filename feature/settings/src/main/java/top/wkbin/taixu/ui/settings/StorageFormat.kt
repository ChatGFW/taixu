package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import top.wkbin.taixu.runtime.StorageRiskLevel
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

/** 分类展示顺序与 runtime `STORAGE_CATEGORY_INFO` 一致；未知分类按哈希落到色板。 */
internal val STORAGE_CATEGORY_ORDER = listOf(
    "system", "toolchains", "projects", "home", "plugins", "conversations", "cache", "logs", "app_data",
)
private val CATEGORY_PALETTE_INDEX = mapOf(
    "system" to 1, "toolchains" to 5, "projects" to 2, "home" to 7, "plugins" to 3,
    "conversations" to 6, "cache" to 10, "logs" to 11, "app_data" to 0,
)

internal fun formatStorageSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

internal fun formatStorageShare(part: Long, total: Long): String {
    if (total <= 0L || part <= 0L) return "0%"
    val pct = part * 100.0 / total
    return when {
        pct >= 10 -> String.format(Locale.US, "%.0f%%", pct)
        pct >= 0.1 -> String.format(Locale.US, "%.1f%%", pct)
        else -> "<0.1%"
    }
}

internal fun formatStorageCount(count: Int): String = when {
    count >= 100_000_000 -> String.format(Locale.US, "%.1f 亿", count / 100_000_000.0)
    count >= 10_000 -> String.format(Locale.US, "%.1f 万", count / 10_000.0)
    else -> count.toString()
}

internal fun formatStorageAge(modified: Long, now: Long = System.currentTimeMillis()): String {
    if (modified <= 0L) return "—"
    val minutes = (now - modified).coerceAtLeast(0L) / 60_000
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 60 * 24 -> "${minutes / 60} 小时前"
        minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)} 天前"
        minutes < 60 * 24 * 365 -> "${minutes / (60 * 24 * 30)} 个月前"
        else -> "${minutes / (60 * 24 * 365)} 年前"
    }
}

internal fun formatDuration(ms: Long): String =
    if (ms < 1000) "$ms ms" else String.format(Locale.US, "%.1f s", ms / 1000.0)

@Composable
internal fun storageCategoryColor(categoryId: String): Color {
    val palette = semanticColors().categorical
    val index = CATEGORY_PALETTE_INDEX[categoryId] ?: (categoryId.hashCode() and Int.MAX_VALUE)
    return palette[index % palette.size]
}

/** 同一分类内的条目沿明度渐变，保持归属可辨又能区分相邻块。 */
@Composable
internal fun storageEntryShade(base: Color, index: Int, count: Int): Color {
    if (count <= 1) return base
    val t = index.toFloat() / (count - 1).coerceAtLeast(1)
    return lerp(base, RuntimeTheme.colorScheme.surface, 0.08f + 0.45f * t)
}

internal fun Color.readableOn(): Color = if (luminance() > 0.45f) Color.Black.copy(alpha = 0.82f) else Color.White

internal fun storageCategoryIcon(categoryId: String): RuntimeIconName = when (categoryId) {
    "system" -> RuntimeIconName.Linux
    "toolchains" -> RuntimeIconName.Wrench
    "projects" -> RuntimeIconName.Code
    "home" -> RuntimeIconName.Home
    "plugins" -> RuntimeIconName.Extension
    "conversations" -> RuntimeIconName.Chat
    "cache" -> RuntimeIconName.Download
    "logs" -> RuntimeIconName.Logs
    "app_data" -> RuntimeIconName.Tune
    else -> RuntimeIconName.Storage
}

@Immutable
internal data class StorageRiskStyle(val label: String, val container: Color, val content: Color, val accent: Color)

@Composable
internal fun storageRiskStyle(level: StorageRiskLevel): StorageRiskStyle = when (level) {
    StorageRiskLevel.SAFE -> semanticColors().let { StorageRiskStyle("可安全清理", it.successContainer, it.onSuccessContainer, it.success) }
    StorageRiskLevel.CAUTION -> semanticColors().let { StorageRiskStyle("清理后需重建", it.warningContainer, it.onWarningContainer, it.warning) }
    StorageRiskLevel.DANGEROUS -> RuntimeTheme.colorScheme.let {
        StorageRiskStyle("唯一数据 · 谨慎", it.errorContainer, it.onErrorContainer, it.error)
    }
    StorageRiskLevel.READONLY -> RuntimeTheme.colorScheme.let {
        StorageRiskStyle("由所属功能管理", it.surfaceContainerHighest, it.onSurfaceVariant, it.outline)
    }
}

/** 单行胶囊标签：风险等级、统计提示等。 */
@Composable
internal fun StoragePill(text: String, container: Color, content: Color, modifier: Modifier = Modifier) {
    Box(modifier.squircleBackground(container, 8.dp)) {
        Text(
            text, color = content, style = RuntimeTheme.typography.labelSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun StorageRiskPill(level: StorageRiskLevel, modifier: Modifier = Modifier) {
    val style = storageRiskStyle(level)
    StoragePill(style.label, style.container, style.content, modifier)
}

@Composable
internal fun StorageDot(color: Color, size: Dp = 10.dp) {
    Box(Modifier.size(size).squircleBackground(color, size / 2))
}
