package top.wkbin.taixu.ui.developer

import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.InfoRow
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.developer.LocalizedText as Text
import top.wkbin.taixu.ui.miuix.RuntimeTheme

/**
 * RootFS 维护模式卡片：
 * 开启后自动停止残留容器并锁定命令执行，同时通过系统 SAF 开放所选发行版 `rootfs` 目录给外部文件管理器检修；
 * 关闭后立即撤销 SAF URI 授权并解锁运行。
 */
@Composable
internal fun RuntimeMaintenanceCard(
    state: RuntimeReliabilityUiState,
    viewModel: RuntimeReliabilityViewModel?,
) {
    val context = LocalContext.current
    val activeDistro = state.maintenanceDistro
    val maintenanceOn = !activeDistro.isNullOrBlank()

    RuntimeCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconTile(RuntimeIconName.FolderOpen)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("RootFS 维护模式（SAF）", style = RuntimeTheme.typography.titleMedium)
                Text(
                    if (maintenanceOn) {
                        "已开放「$activeDistro」Linux 根目录读写，容器启动已暂停保护"
                    } else {
                        "默认仅暴露 workspace；需修改 /etc 或系统库时可临时开放 rootfs"
                    },
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusBadge(if (maintenanceOn) "维护锁定中" else "未开启")
        }
        Spacer(Modifier.height(10.dp))
        InfoRow("目标发行版", activeDistro ?: state.selectedDistro)
        Spacer(Modifier.height(12.dp))
        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
            if (!maintenanceOn) {
                RuntimeOutlinedButton(
                    onClick = { viewModel?.setRootfsMaintenanceMode(context, enable = true) },
                    enabled = !state.busy && state.selectedDistro in state.installedDistros,
                ) {
                    Text("开启维护模式并停机")
                }
            } else {
                RuntimeButton(
                    onClick = { viewModel?.setRootfsMaintenanceMode(context, enable = false) },
                    enabled = !state.busy,
                ) {
                    Text("关闭维护并撤销授权")
                }
                RuntimeOutlinedButton(
                    onClick = {
                        val authority = "${context.packageName}.documents"
                        val rootUri = DocumentsContract.buildRootUri(authority, "taixu_root")
                        val intent = Intent(Intent.ACTION_VIEW, rootUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }.onFailure {
                            Toast.makeText(
                                context,
                                "请打开系统「文件」或 MT 管理器，在侧栏选择「太墟 → rootfs」访问",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                ) {
                    Text("打开文件管理")
                }
            }
        }
    }
}
