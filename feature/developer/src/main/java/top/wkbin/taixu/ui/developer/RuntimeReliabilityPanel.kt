package top.wkbin.taixu.ui.developer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.runtime.SafeModeState
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.InfoRow
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.SectionHeader
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.developer.LocalizedText as Text
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun RuntimeReliabilityPanel(
    viewModel: RuntimeReliabilityViewModel? = previewOrNull { koinViewModel() },
) {
    val state by viewModel?.uiState?.collectAsStateWithLifecycle()
        ?: previewStateOf(RuntimeReliabilityUiState())

    SectionHeader("运行时自愈与快照", "PRoot 进程回收、.l2s 迁移、LKG 健康基线及容器快照备份")

    state.statusMessage?.let { msg ->
        NoticeBanner(text = msg, isError = state.statusIsError)
    }

    RuntimeCard(Modifier.fillMaxWidth()) {
        val report = state.report
        val safeState = report?.safeMode?.state ?: SafeModeState.OFF
        val safeBadge = when (safeState) {
            SafeModeState.OFF -> "正常运行"
            SafeModeState.PROBATION -> "恢复观察期"
            SafeModeState.ON -> "救援模式"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconTile(RuntimeIconName.Shield)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("自愈诊断（${state.selectedDistro}）", style = RuntimeTheme.typography.titleMedium)
                Text(
                    if (report == null) "正在收集诊断基线…"
                    else "异常记录 ${report.recentErrorCount} · 阶段事件 ${report.recentStageCount}",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusBadge(safeBadge)
        }
        if (state.installedDistros.size > 1) {
            Spacer(Modifier.height(10.dp))
            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                state.installedDistros.forEach { distro ->
                    RuntimeOutlinedButton(
                        onClick = { viewModel?.selectDistro(distro) },
                        enabled = !state.busy && distro != state.selectedDistro,
                    ) { Text(distro) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        InfoRow("高危启动配置", "${report?.hazards?.size ?: 0} 项")
        Spacer(Modifier.height(6.dp))
        val l2sText = report?.l2sSummary?.let {
            if (!it.present) "无" else "${it.entryCount} 条（${if (it.isSymlinkHazard) "异常链接" else "正常"}）"
        } ?: "-"
        InfoRow("PRoot .l2s 缓存", l2sText)
        Spacer(Modifier.height(6.dp))
        val lkgText = state.lkgSnapshot?.let { snap ->
            "${formatTimestamp(snap.recordedAtMs)} · 工具 ${snap.installedTools.size}"
        } ?: "尚未固化"
        InfoRow("LKG 健康基线", lkgText)

        report?.recommendations?.take(3)?.takeIf { it.isNotEmpty() }?.let { tips ->
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(RuntimeTheme.colorScheme.surfaceContainer, 12.dp)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tips.forEach { tip ->
                    Text("• $tip", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
            RuntimeOutlinedButton(onClick = { viewModel?.refresh() }, enabled = !state.busy) { Text("刷新") }
            RuntimeOutlinedButton(onClick = { viewModel?.reapOrphanedProot() }, enabled = !state.busy) { Text("清理孤儿进程") }
            RuntimeOutlinedButton(onClick = { viewModel?.materializeL2s() }, enabled = !state.busy) { Text("物化 .l2s") }
        }
        Spacer(Modifier.height(8.dp))
        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
            RuntimeOutlinedButton(onClick = { viewModel?.pinLkgNow() }, enabled = !state.busy) { Text("固化 LKG") }
            if ((report?.hazards?.size ?: 0) > 0) {
                RuntimeButton(onClick = { viewModel?.quarantineAllHazards() }, enabled = !state.busy) { Text("隔离高危项") }
            }
            if (safeState == SafeModeState.ON) {
                RuntimeButton(onClick = { viewModel?.toggleSafeMode(enter = false) }, enabled = !state.busy) { Text("退出救援") }
            } else {
                RuntimeTextButton(onClick = { viewModel?.toggleSafeMode(enter = true) }, enabled = !state.busy) { Text("进入救援") }
            }
            RuntimeOutlinedButton(
                onClick = { viewModel?.disableThirdPartyMcpAndRecover() },
                enabled = !state.busy,
            ) { Text("停用第三方 MCP 并救援") }
        }
    }

    RuntimeMaintenanceCard(state = state, viewModel = viewModel)
    RuntimeSnapshotCard(state = state, viewModel = viewModel)
}

private fun formatTimestamp(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
