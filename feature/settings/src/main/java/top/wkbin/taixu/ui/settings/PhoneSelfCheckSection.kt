package top.wkbin.taixu.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckMode
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckProfile
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckReport
import top.wkbin.taixu.runtime.gui.selfcheck.StageStatus
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

@Composable
internal fun PhoneSelfCheckSection(
    localOcrEnabled: Boolean,
    localOcrStatus: String,
    selfCheckRunning: Boolean,
    selfCheckReport: PhoneSelfCheckReport?,
    onToggleLocalOcr: (Boolean) -> Unit,
    onRunSelfCheck: (PhoneSelfCheckMode, PhoneSelfCheckProfile) -> Unit,
) {
    val context = LocalContext.current

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeSectionTitle("端侧文字识别与真机一键体检")

        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.Document,
                title = "端侧本地 OCR 兜底识别",
                subtitle = localOcrStatus,
                checked = localOcrEnabled,
                change = onToggleLocalOcr,
            )
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "一键拉起本地靶场，顺序验证 权限 → 截屏非黑帧 → 控件树 → 端侧 OCR → 点击计数 → 中英文输入闭环。",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeButton(
                        enabled = !selfCheckRunning,
                        onClick = { onRunSelfCheck(PhoneSelfCheckMode.MAIN_SCREEN, PhoneSelfCheckProfile.FULL) },
                    ) {
                        SelfCheckButtonContent(selfCheckRunning, "主屏全链路自检")
                    }
                    RuntimeOutlinedButton(
                        enabled = !selfCheckRunning,
                        onClick = { onRunSelfCheck(PhoneSelfCheckMode.VIRTUAL_DISPLAY, PhoneSelfCheckProfile.FULL) },
                    ) {
                        SelfCheckButtonContent(selfCheckRunning, "分身虚拟屏自检")
                    }
                }
            }
        }

        selfCheckReport?.let { report ->
            RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NoticeBanner(
                        text = "${report.mode.label}（${report.totalDurationMs}ms）：${report.summary}",
                        isError = !report.overallPassed,
                    )
                    report.items.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "[${item.status.badge}] ${item.stage.label}",
                                style = RuntimeTheme.typography.labelMedium,
                                color = when (item.status) {
                                    StageStatus.PASS -> successStatusColor()
                                    StageStatus.FAIL -> RuntimeTheme.colorScheme.error
                                    StageStatus.WARN -> RuntimeTheme.colorScheme.primary
                                    StageStatus.SKIPPED -> RuntimeTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Text(
                                "${item.durationMs}ms",
                                style = RuntimeTheme.typography.bodySmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            item.detail,
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RuntimeTextButton(
                        onClick = { copyDiagnosticReport(context, report) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("复制自检诊断报告")
                    }
                }
            }
        }
    }
}

@Composable
private fun SelfCheckButtonContent(running: Boolean, label: String) {
    if (running) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeCircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("体检中…")
        }
    } else {
        Text(label)
    }
}

private fun copyDiagnosticReport(context: Context, report: PhoneSelfCheckReport) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("taixu_phone_selfcheck", report.formatDiagnosticText()))
    Toast.makeText(context, "已复制链路自检报告", Toast.LENGTH_SHORT).show()
}
