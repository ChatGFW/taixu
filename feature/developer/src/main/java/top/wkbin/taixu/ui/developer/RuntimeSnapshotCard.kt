package top.wkbin.taixu.ui.developer

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.runtime.rootfs.SnapshotFileInfo
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.developer.LocalizedText as Text
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun RuntimeSnapshotCard(
    state: RuntimeReliabilityUiState,
    viewModel: RuntimeReliabilityViewModel?,
) {
    val context = LocalContext.current
    var pendingRestore by remember { mutableStateOf<SnapshotFileInfo?>(null) }
    var pendingDelete by remember { mutableStateOf<SnapshotFileInfo?>(null) }
    var pendingSafSave by remember { mutableStateOf<SnapshotFileInfo?>(null) }
    var pendingExternalUri by remember { mutableStateOf<Uri?>(null) }
    var importTargetDistro by remember { mutableStateOf("ubuntu-imported") }
    var showCloneDialog by remember { mutableStateOf(false) }
    var cloneTargetDistro by remember(state.selectedDistro) { mutableStateOf("${state.selectedDistro}-lab") }

    val saveToDeviceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val info = pendingSafSave
        pendingSafSave = null
        if (uri != null && info != null) {
            viewModel?.exportSnapshotToUri(context, uri, info)
        }
    }
    val importFromDeviceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importTargetDistro = "${state.selectedDistro}-imported"
            pendingExternalUri = uri
        }
    }

    pendingRestore?.let { info ->
        val targetDistro = info.manifest?.distroId ?: state.selectedDistro
        RuntimeAlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("恢复容器快照？") },
            text = {
                Text("将使用 ${info.file.name}（SHA-256 校验 + 原子切换）覆盖恢复「${targetDistro}」RootFS 与主目录。")
            },
            confirmButton = {
                RuntimeButton(onClick = { pendingRestore = null; viewModel?.restoreSnapshot(info, targetDistro) }) {
                    Text("确认恢复")
                }
            },
            dismissButton = { RuntimeTextButton(onClick = { pendingRestore = null }) { Text("取消") } },
        )
    }

    pendingDelete?.let { info ->
        RuntimeAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除快照文件？") },
            text = { Text("将永久删除本地快照 ${info.file.name} 及其 `.sha256` 校验文件。") },
            confirmButton = {
                RuntimeButton(onClick = { pendingDelete = null; viewModel?.deleteSnapshot(info) }) { Text("删除") }
            },
            dismissButton = { RuntimeTextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }

    pendingExternalUri?.let { uri ->
        RuntimeAlertDialog(
            onDismissRequest = { pendingExternalUri = null },
            title = { Text("从外部快照导入沙箱") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "指定目标沙箱 ID（若不存在将创建独立实例；若同名则原子覆盖）。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    RuntimeFilledTextField(
                        value = importTargetDistro,
                        onValueChange = { importTargetDistro = it },
                        modifier = Modifier.fillMaxWidth(),
                        labelText = resolveLocalizedString("目标沙箱 ID"),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                RuntimeButton(
                    onClick = {
                        pendingExternalUri = null
                        viewModel?.importSnapshotFromUri(context, uri, importTargetDistro)
                    },
                    enabled = importTargetDistro.isNotBlank(),
                ) { Text("开始导入") }
            },
            dismissButton = { RuntimeTextButton(onClick = { pendingExternalUri = null }) { Text("取消") } },
        )
    }

    if (showCloneDialog) {
        RuntimeAlertDialog(
            onDismissRequest = { showCloneDialog = false },
            title = { Text("克隆「${state.selectedDistro}」为独立沙箱") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "完整复制 RootFS 与用户主目录到新沙箱，互不干扰。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    RuntimeFilledTextField(
                        value = cloneTargetDistro,
                        onValueChange = { cloneTargetDistro = it },
                        modifier = Modifier.fillMaxWidth(),
                        labelText = resolveLocalizedString("新沙箱 ID"),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                RuntimeButton(
                    onClick = {
                        showCloneDialog = false
                        viewModel?.cloneCurrentDistro(cloneTargetDistro)
                    },
                    enabled = cloneTargetDistro.isNotBlank() && cloneTargetDistro.trim() != state.selectedDistro,
                ) { Text("开始克隆") }
            },
            dismissButton = { RuntimeTextButton(onClick = { showCloneDialog = false }) { Text("取消") } },
        )
    }

    RuntimeCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconTile(RuntimeIconName.Package)
            Column(modifier = Modifier.weight(1f)) {
                Text("容器快照备份、迁移与克隆", style = RuntimeTheme.typography.titleMedium)
                Text(
                    "支持导出到设备公共存储跨机迁移、外部快照导入及一键克隆沙箱",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
            RuntimeButton(
                onClick = { viewModel?.exportSnapshot() },
                enabled = !state.busy && state.selectedDistro in state.installedDistros,
            ) { Text("导出快照") }
            RuntimeOutlinedButton(
                onClick = { showCloneDialog = true },
                enabled = !state.busy && state.selectedDistro in state.installedDistros,
            ) { Text("克隆沙箱") }
            RuntimeOutlinedButton(
                onClick = {
                    importFromDeviceLauncher.launch(arrayOf("application/gzip", "application/x-gzip", "application/x-xz", "application/zstd", "application/octet-stream"))
                },
                enabled = !state.busy,
            ) { Text("导入外部快照") }
        }
        Spacer(Modifier.height(12.dp))
        if (state.snapshots.isEmpty()) {
            Text("暂无本地容器快照。", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.snapshots.forEach { info ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleBackground(RuntimeTheme.colorScheme.surfaceContainer, 12.dp)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                info.file.name,
                                style = RuntimeTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sizeMb = String.format("%.1f MB", info.sizeBytes.toDouble() / (1024.0 * 1024.0))
                            val distroLabel = info.manifest?.distroId ?: "未知系统"
                            Text(
                                "$distroLabel · $sizeMb · ${formatSnapshotTs(info.manifest?.createdAtMs ?: info.lastModifiedMs)}",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RuntimeOutlinedButton(
                            onClick = {
                                pendingSafSave = info
                                saveToDeviceLauncher.launch(info.file.name)
                            },
                            enabled = !state.busy,
                        ) { Text("另存") }
                        RuntimeOutlinedButton(onClick = { pendingRestore = info }, enabled = !state.busy) { Text("恢复") }
                        RuntimeTextButton(onClick = { pendingDelete = info }, enabled = !state.busy) { Text("删除") }
                    }
                }
            }
        }
    }
}

private fun formatSnapshotTs(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
