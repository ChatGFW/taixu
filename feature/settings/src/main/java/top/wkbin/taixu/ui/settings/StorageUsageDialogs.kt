package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.StorageRiskLevel
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text

/** 清理确认与条目详情弹窗；所有清理只作用于最近一次扫描生成的计划。 */
@Composable
internal fun StorageCleanupDialogs(target: CleanupDialogTarget, viewModel: StorageUsageViewModel?, dependencyBytes: Long) {
    val dismiss = { viewModel?.dismissDialog() ?: Unit }
    when (target) {
        CleanupDialogTarget.QuickSafe -> ConfirmDialog(
            "清理过期归档日志？", "立即清理", dismiss, { viewModel?.quickSafeClean() },
            listOf("清理超过 7 天、扫描后未改变的 .log.gz 与 .log.数字 归档日志", "当前日志、安装资源与回滚备份会保留"),
            note = "历史诊断信息将被删除。请先关闭终端并停止运行中的任务。",
        )
        CleanupDialogTarget.AllProjectBuilds -> ConfirmDialog(
            "清理已识别项目缓存？", "确认清理", dismiss, { viewModel?.cleanProjectBuilds() },
            listOf("Gradle 工程的 .gradle 与 Dart/Flutter 工程的 .dart_tool", "build、dist、out、target 和未识别目录由工作区管理"),
            note = "下次构建需重新生成缓存，可能需要执行 pub get；请先停止任务。", warning = true,
        )
        CleanupDialogTarget.DependencyCaches -> ConfirmDialog(
            "清理依赖下载缓存？", "清理 ${formatStorageSize(dependencyBytes)}", dismiss, { viewModel?.cleanDependencyCaches() },
            listOf("Gradle 下载依赖、Pip / NPM / Go 下载缓存、Cargo 归档与 APT 软件包", "只删除超过 7 天且未修改的文件，锁文件与下载中的文件保留"),
            note = "需要联网重新下载，离线构建可能受影响。请先停止终端、构建和服务。", warning = true,
        )
        is CleanupDialogTarget.CategoryTarget -> {
            val category = target.category
            ConfirmDialog(
                "清理「${category.name}」？", "确认清理", dismiss, { viewModel?.clearCategory(category.id) },
                listOf("预计删除 ${formatStorageSize(category.reclaimableBytes)}（文件大小）") +
                    category.entries.filter { it.cleanable }.map { "${it.name}：${formatStorageSize(it.reclaimableBytes)}" },
                note = category.cleanupHint, warning = category.riskLevel != StorageRiskLevel.SAFE,
            )
        }
        is CleanupDialogTarget.EntryTarget -> {
            val entry = target.entry
            RuntimeAlertDialog(
                onDismissRequest = dismiss,
                title = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        StorageRiskPill(entry.riskLevel)
                        DetailLine("占用", formatStorageSize(entry.bytes))
                        DetailLine("文件数", formatStorageCount(entry.fileCount))
                        if (entry.newestModified > 0) DetailLine("最近修改", formatStorageAge(entry.newestModified))
                        if (entry.group.isNotBlank()) DetailLine("归属", entry.group)
                        DetailLine("可释放", formatStorageSize(entry.reclaimableBytes))
                        Text(entry.cleanupHint ?: entry.detail, style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant)
                        entry.path?.let {
                            Text(it, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                        }
                        if (entry.cleanable && entry.riskLevel == StorageRiskLevel.DANGEROUS) {
                            Text("此项清理将永久删除对应数据，操作不可撤销！", style = RuntimeTheme.typography.bodySmall,
                                color = RuntimeTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    if (entry.cleanable) RuntimeTextButton(onClick = { viewModel?.clearEntry(target.categoryId, entry.id, entry.name) }) {
                        Text("清理 ${formatStorageSize(entry.reclaimableBytes)}")
                    } else RuntimeTextButton(onClick = dismiss) { Text("知道了") }
                },
                dismissButton = if (entry.cleanable) ({ RuntimeTextButton(onClick = dismiss) { Text("取消") } }) else null,
            )
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = RuntimeTheme.typography.bodyMedium, color = RuntimeTheme.colorScheme.onSurfaceVariant)
        Text(value, style = RuntimeTheme.typography.bodyMedium, maxLines = 1)
    }
}

@Composable
private fun ConfirmDialog(
    title: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    bullets: List<String>,
    note: String? = null,
    warning: Boolean = false,
) = RuntimeAlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            bullets.forEach { Text("• $it", style = RuntimeTheme.typography.bodyMedium) }
            note?.let {
                Text(it, style = RuntimeTheme.typography.bodySmall,
                    color = if (warning) semanticColors().warning else RuntimeTheme.colorScheme.primary)
            }
        }
    },
    confirmButton = { RuntimeTextButton(onClick = onConfirm) { Text(confirm) } },
    dismissButton = { RuntimeTextButton(onClick = onDismiss) { Text("取消") } },
)
