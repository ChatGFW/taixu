package top.wkbin.taixu.ui.developer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.logging.ProcessExitDiagnostics
import top.wkbin.taixu.core.common.logging.ProcessExitSnapshot
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton as OutlinedButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.developer.LocalizedText as Text
import top.wkbin.taixu.ui.miuix.RuntimeTheme

@Composable
internal fun ProcessExitDiagnosticsCard() {
    val context = LocalContext.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<ProcessExitSnapshot?>(null) }

    LaunchedEffect(refreshTick, preview) {
        snapshot = if (preview) {
            ProcessExitSnapshot(supported = true, available = true, records = emptyList())
        } else {
            withContext(Dispatchers.IO) { ProcessExitDiagnostics.snapshot(context) }
        }
    }

    val formatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    RuntimeCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(RuntimeIconName.Info)
            Column(Modifier.weight(1f)) {
                Text("系统历史退出原因", style = RuntimeTheme.typography.titleMedium)
                Text(
                    "Android 11+ ApplicationExitInfo（LMK / ANR / 冻结强杀，仅采集无内容元数据）",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            val current = snapshot
            val badgeText = when {
                current == null -> "读取中"
                !current.supported -> "需 Android 11+"
                !current.available -> "不可用"
                else -> "${current.records.size} 条"
            }
            StatusBadge(badgeText)
        }

        val current = snapshot
        if (current != null && current.supported && current.available) {
            if (current.records.isEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "暂无最近进程异常退出记录",
                    style = RuntimeTheme.typography.bodyMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                current.records.forEach { record ->
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val isError = ProcessExitDiagnostics.isAbnormalExit(record.reasonCode)
                        StatusBadge(
                            record.reasonLabel,
                            if (isError) RuntimeTheme.colorScheme.error else RuntimeTheme.colorScheme.secondary,
                        )
                        StatusBadge(record.importanceLabel, RuntimeTheme.colorScheme.tertiary)
                        Text(
                            formatter.format(Date(record.timestampMs)),
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "code=${record.reasonCode} · status=${record.status} · PSS ${record.pssKb / 1024}MB / RSS ${record.rssKb / 1024}MB",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            RuntimeActionRow {
                OutlinedButton(onClick = { refreshTick++ }, modifier = Modifier) {
                    Text("刷新")
                }
                OutlinedButton(
                    onClick = {
                        val summary = ProcessExitDiagnostics.formatSummary(current)
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("TaiXu Process Exits", summary))
                        Toast.makeText(context, "已复制进程退出诊断摘要", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier,
                ) {
                    Text("复制摘要")
                }
            }
        }
    }
}
