package top.wkbin.taixu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import top.wkbin.taixu.runtime.StorageAgeStat
import top.wkbin.taixu.runtime.StorageCategory
import top.wkbin.taixu.runtime.StorageEntry
import top.wkbin.taixu.runtime.StorageLargeFile
import top.wkbin.taixu.runtime.StorageRiskLevel
import top.wkbin.taixu.runtime.StorageSizeBucket
import top.wkbin.taixu.runtime.StorageTypeStat
import top.wkbin.taixu.runtime.StorageUsage
import top.wkbin.taixu.ui.components.FoldablePreviews
import top.wkbin.taixu.ui.components.RuntimePreview

private const val MB = 1024L * 1024

private fun sampleEntry(category: String, name: String, mb: Long, group: String = "debian", reclaim: Long = 0,
                        risk: StorageRiskLevel = StorageRiskLevel.READONLY) = StorageEntry(
    id = "$category:$name", name = name, detail = "示例数据", bytes = mb * MB, cleanable = reclaim > 0, riskLevel = risk,
    reclaimableBytes = reclaim * MB, group = group, fileCount = (mb * 37).toInt(),
    newestModified = System.currentTimeMillis() - mb * 3_600_000,
)

private fun sampleCategory(id: String, name: String, vararg entries: StorageEntry) = StorageCategory(
    id = id, name = name, description = "示例分类说明", bytes = entries.sumOf { it.bytes }, entries = entries.toList(),
    reclaimableBytes = entries.sumOf { it.reclaimableBytes }, cleanable = entries.any { it.cleanable },
    fileCount = entries.sumOf { it.fileCount },
)

internal fun sampleStorageUsage(): StorageUsage {
    val categories = listOf(
        sampleCategory("system", "Linux 系统", sampleEntry("system", "系统程序 /usr", 1800), sampleEntry("system", "软件包数据库 /var/lib", 260)),
        sampleCategory("toolchains", "开发环境与运行时", sampleEntry("toolchains", "android-sdk", 2400), sampleEntry("toolchains", "flutter", 1300),
            sampleEntry("toolchains", "~/.rustup", 900)),
        sampleCategory("projects", "项目与工作区", sampleEntry("projects", "源码与产物", 420, "demo-app"),
            sampleEntry("projects", "Gradle 缓存", 310, "demo-app", 180, StorageRiskLevel.CAUTION)),
        sampleCategory("plugins", "插件与模型", sampleEntry("plugins", "llama · 数据与模型", 3900)),
        sampleCategory("cache", "缓存与安装资源", sampleEntry("cache", "Gradle 下载依赖", 1100, reclaim = 640, risk = StorageRiskLevel.CAUTION),
            sampleEntry("cache", "APT 已下载软件包", 230, reclaim = 230, risk = StorageRiskLevel.CAUTION)),
        sampleCategory("logs", "日志与临时文件", sampleEntry("logs", "运行日志", 64, "应用", 48, StorageRiskLevel.SAFE)),
        sampleCategory("app_data", "应用数据", sampleEntry("app_data", "WebView 数据", 120, "应用")),
    )
    return StorageUsage(
        availableBytes = 38_000 * MB, deviceTotalBytes = 128_000 * MB, categories = categories,
        safeCleanableBytes = 48 * MB, cautionCleanableBytes = 1050 * MB, projectCleanableBytes = 180 * MB,
        totalFiles = 412_345, totalDirectories = 51_200, scanDurationMs = 4_200,
        fileTypes = listOf(StorageTypeStat("model", "模型与数据库", 3900 * MB, 12), StorageTypeStat("binary", "程序与库", 3100 * MB, 9000),
            StorageTypeStat("archive", "压缩包与安装包", 1500 * MB, 800), StorageTypeStat("code", "源码与脚本", 900 * MB, 120_000)),
        ageBuckets = listOf(StorageAgeStat("week", "7 天内", 900 * MB, 3000), StorageAgeStat("month", "30 天内", 2100 * MB, 9000),
            StorageAgeStat("quarter", "90 天内", 4200 * MB, 80_000), StorageAgeStat("year", "1 年内", 3600 * MB, 200_000),
            StorageAgeStat("older", "1 年以上", 2000 * MB, 120_000)),
        sizeBuckets = listOf(StorageSizeBucket("tiny", "< 64 KB", 1200 * MB, 380_000), StorageSizeBucket("small", "64 KB – 1 MB", 2100 * MB, 25_000),
            StorageSizeBucket("medium", "1 – 16 MB", 3300 * MB, 1200), StorageSizeBucket("large", "16 – 128 MB", 2600 * MB, 80),
            StorageSizeBucket("huge", "≥ 128 MB", 3900 * MB, 3)),
        largestFiles = listOf(
            StorageLargeFile("debian:/opt/taixu/data/llama/qwen.gguf", 3800 * MB, System.currentTimeMillis(), "plugins", "llama · 数据与模型"),
            StorageLargeFile("debian:~/.gradle/caches/modules-2/files-2.1/aapt2.jar", 210 * MB, 0, "cache", "Gradle 下载依赖"),
        ),
    )
}

@FoldablePreviews
@Preview(name = "深层设置 · 窄屏大字体", widthDp = 320, heightDp = 720, fontScale = 1.3f, locale = "zh")
@Preview(name = "Detail · Dark", widthDp = 360, heightDp = 800, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES, locale = "en")
@Composable
private fun StorageUsageScreenPreview() {
    RuntimePreview {
        StorageUsageScreen(onBack = { }, viewModel = null, previewState = StorageUsageUiState(usage = sampleStorageUsage()))
    }
}

@Preview(name = "存储 · 树图", widthDp = 360, heightDp = 800, locale = "zh")
@Composable
private fun StorageTreemapPreview() {
    RuntimePreview {
        StorageUsageScreen(onBack = { }, viewModel = null,
            previewState = StorageUsageUiState(usage = sampleStorageUsage(), viewMode = StorageViewMode.TREEMAP))
    }
}

@Preview(name = "存储 · 环图", widthDp = 360, heightDp = 800, locale = "zh")
@Composable
private fun StorageSunburstPreview() {
    RuntimePreview {
        StorageUsageScreen(onBack = { }, viewModel = null,
            previewState = StorageUsageUiState(usage = sampleStorageUsage(), viewMode = StorageViewMode.SUNBURST))
    }
}

@Preview(name = "存储 · 分析", widthDp = 360, heightDp = 800, locale = "zh")
@Composable
private fun StorageInsightsPreview() {
    RuntimePreview {
        StorageUsageScreen(onBack = { }, viewModel = null,
            previewState = StorageUsageUiState(usage = sampleStorageUsage(), viewMode = StorageViewMode.INSIGHTS))
    }
}
