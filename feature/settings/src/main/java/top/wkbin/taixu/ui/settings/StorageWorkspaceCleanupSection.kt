package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleBackground
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.core.model.WorkspaceCleanupItem
import top.wkbin.taixu.core.model.WorkspaceCleanupPlan
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.core.model.WorkspaceTrashBatch
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupInventory
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.FilterChip
import top.wkbin.taixu.ui.miuix.FilterChipDefaults
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text

@Immutable
data class WorkspaceCleanupUiState(
    val workspaces: List<String> = emptyList(),
    val selectedWorkspace: String = "default",
    val inventory: WorkspaceCleanupInventory? = null,
    val plan: WorkspaceCleanupPlan? = null,
    val selectedPaths: Set<String> = emptySet(),
    val trashBatches: List<WorkspaceTrashBatch> = emptyList(),
    val busy: Boolean = false,
)

/** 工作区登记清理与回收站卡片：先生成分级计划并勾选确认，默认进同分区回收站可撤销。 */
@Composable
internal fun StorageWorkspaceCleanupCard(
    state: WorkspaceCleanupUiState,
    onSelectWorkspace: (String) -> Unit,
    onGeneratePlan: () -> Unit,
    onTogglePath: (String) -> Unit,
    onApplyPlan: (WorkspaceDeletionMode?) -> Unit,
    onRestoreBatch: (String) -> Unit,
    onPurgeTrash: (String?) -> Unit,
) {
    var confirmApplyMode by remember { mutableStateOf<Pair<Boolean, WorkspaceDeletionMode?>>(false to null) }
    var confirmPurgeBatch by remember { mutableStateOf<Pair<Boolean, String?>>(false to null) }

    val plan = state.plan
    val actionableItems = remember(plan) {
        plan?.items.orEmpty().filter { it.tier != WorkspaceCleanupTier.PROTECTED }
    }
    val selectedItems = remember(actionableItems, state.selectedPaths) {
        actionableItems.filter { it.relativePath in state.selectedPaths }
    }
    val selectedBytes = remember(selectedItems) { selectedItems.sumOf { it.sizeBytes } }

    if (confirmApplyMode.first && plan != null) {
        val mode = confirmApplyMode.second
        val modeLabel = when (mode) {
            WorkspaceDeletionMode.DIRECT -> "直接永久删除（立即释放空间，不可撤销）"
            WorkspaceDeletionMode.TRASH -> "全部移入同分区回收站（7 天内可撤销）"
            null -> "按推荐方式执行（常规文件进回收站，≥100MB 可重建产物直接释放）"
        }
        RuntimeAlertDialog(
            onDismissRequest = { confirmApplyMode = false to null },
            title = { Text("确认清理 ${selectedItems.size} 个文件？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("预计处理：${formatStorageSize(selectedBytes)}", style = RuntimeTheme.typography.bodyMedium)
                    Text("执行方式：$modeLabel", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                    Text("未登记文件、源码/密钥、Git 受保护文件均已自动排除。", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    confirmApplyMode = false to null
                    onApplyPlan(mode)
                }) { Text("确认执行") }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { confirmApplyMode = false to null }) { Text("取消") }
            },
        )
    }

    if (confirmPurgeBatch.first) {
        val batchId = confirmPurgeBatch.second
        RuntimeAlertDialog(
            onDismissRequest = { confirmPurgeBatch = false to null },
            title = { Text(if (batchId == null) "清空全部回收站？" else "永久删除该回收站批次？") },
            text = {
                Text(
                    "永久删除后不可撤销，并将立即释放对应磁盘空间。",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    confirmPurgeBatch = false to null
                    onPurgeTrash(batchId)
                }) { Text("永久清空", color = RuntimeTheme.colorScheme.error) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { confirmPurgeBatch = false to null }) { Text("取消") }
            },
        )
    }

    SettingsDetailCard(Modifier.fillMaxWidth()) {
        Text("工作区登记清理与回收站", style = RuntimeTheme.typography.titleMedium)
        Text(
            "按文件登记表与 .taixu-tmp/ 托管临时区分级清理；未登记文件默认保留，删除默认进同分区回收站。",
            style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )

        if (state.workspaces.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.workspaces, key = { it }) { ws ->
                    FilterChip(
                        selected = ws == state.selectedWorkspace,
                        onClick = { onSelectWorkspace(ws) },
                        label = { Text(if (ws == "default") "默认工作区" else ws, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(),
                    )
                }
            }
        }

        state.inventory?.let { inv ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CleanupStatTile("已登记", "${inv.registeredCount} · ${formatStorageSize(inv.registeredBytes)}", null, Modifier.weight(1f))
                CleanupStatTile("未登记（保留）", "${inv.unregisteredCount} · ${formatStorageSize(inv.unregisteredBytes)}", null, Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CleanupStatTile("托管临时区", "${inv.managedTempCount} · ${formatStorageSize(inv.managedTempBytes)}", semanticColors().success, Modifier.weight(1f))
                CleanupStatTile("回收站占用", "${inv.trashBatchCount} 批 · ${formatStorageSize(inv.trashBytes)}", null, Modifier.weight(1f))
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuntimeFilledTonalButton(
                onClick = onGeneratePlan,
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(if (state.busy) "处理中…" else if (plan == null) "生成清理计划" else "重新生成计划")
            }
            if (selectedItems.isNotEmpty()) {
                RuntimeOutlinedButton(
                    onClick = { confirmApplyMode = true to null },
                    enabled = !state.busy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("清理已选 ${selectedItems.size} 项 (${formatStorageSize(selectedBytes)})")
                }
            }
        }

        if (plan != null) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text(
                "清理计划：低风险 ${formatStorageSize(plan.lowRiskBytes)} · 推荐 ${formatStorageSize(plan.recommendedBytes)} · 待确认 ${formatStorageSize(plan.reviewOnlyBytes)} · 受保护 ${formatStorageSize(plan.protectedBytes)}",
                style = RuntimeTheme.typography.labelMedium,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            if (actionableItems.isEmpty()) {
                Text("当前工作区暂无可清理的已登记或托管临时文件。", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
            } else {
                actionableItems.take(24).forEach { item ->
                    WorkspacePlanItemRow(
                        item = item,
                        selected = item.relativePath in state.selectedPaths,
                        onToggle = { onTogglePath(item.relativePath) },
                    )
                }
                if (actionableItems.size > 24) {
                    Text("…另有 ${actionableItems.size - 24} 项未展开", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (state.trashBatches.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("回收站批次（可撤销）", style = RuntimeTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                RuntimeTextButton(onClick = { confirmPurgeBatch = true to null }, enabled = !state.busy) {
                    Text("全部清空", color = RuntimeTheme.colorScheme.error)
                }
            }
            state.trashBatches.take(6).forEach { batch ->
                WorkspaceTrashBatchRow(
                    batch = batch,
                    enabled = !state.busy,
                    onRestore = { onRestoreBatch(batch.batchId) },
                    onPurge = { confirmPurgeBatch = true to batch.batchId },
                )
            }
        }

        val recentLogs = state.inventory?.recentLogs.orEmpty()
        if (recentLogs.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("最近清理记录", style = RuntimeTheme.typography.titleSmall)
            recentLogs.take(3).forEach { log ->
                Text(
                    "${formatTime(log.executedAt)} · ${log.summary}",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun WorkspacePlanItemRow(item: WorkspaceCleanupItem, selected: Boolean, onToggle: () -> Unit) {
    val tierLabel = when (item.tier) {
        WorkspaceCleanupTier.LOW_RISK -> "低风险"
        WorkspaceCleanupTier.RECOMMENDED -> "推荐"
        WorkspaceCleanupTier.REVIEW_ONLY -> "待确认"
        WorkspaceCleanupTier.PROTECTED -> "受保护"
    }
    val modeLabel = if (item.recommendedMode == WorkspaceDeletionMode.DIRECT) "直删" else "回收站"
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (selected) "☑" else "☐", style = RuntimeTheme.typography.titleSmall, color = RuntimeTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(item.relativePath, style = RuntimeTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "$tierLabel · $modeLabel · ${formatStorageSize(item.sizeBytes)}" +
                    item.purpose.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorkspaceTrashBatchRow(
    batch: WorkspaceTrashBatch,
    enabled: Boolean,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "${batch.entries.size} 个文件 · ${formatStorageSize(batch.totalBytes)}",
                style = RuntimeTheme.typography.bodyMedium,
                maxLines = 1,
            )
            Text(
                "创建于 ${formatTime(batch.createdAt)} · 到期 ${formatTime(batch.expiresAt)}",
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        RuntimeTextButton(onClick = onRestore, enabled = enabled) { Text("撤销") }
        RuntimeTextButton(onClick = onPurge, enabled = enabled) { Text("清空", color = RuntimeTheme.colorScheme.error) }
    }
}

@Composable
private fun CleanupStatTile(label: String, value: String, accent: Color?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .squircleBackground(RuntimeTheme.colorScheme.surfaceContainerLow, cornerRadius = 12.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = RuntimeTheme.typography.labelSmall, color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = RuntimeTheme.typography.titleSmall, color = accent ?: RuntimeTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
