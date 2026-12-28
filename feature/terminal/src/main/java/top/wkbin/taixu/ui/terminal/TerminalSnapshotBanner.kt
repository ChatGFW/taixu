package top.wkbin.taixu.ui.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.runtime.terminal.TerminalTranscriptSnapshot
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun TerminalSnapshotBanner(viewModel: TerminalViewModel?) {
    if (viewModel == null) return
    val snapshots by viewModel.recentSnapshots.collectAsStateWithLifecycle()
    var showDialog by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf<TerminalTranscriptSnapshot?>(null) }

    if (snapshots.isEmpty()) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHigh, 10.dp)
            .clickable {
                inspecting = snapshots.firstOrNull()
                showDialog = true
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RuntimeIcon(RuntimeIconName.History, Modifier.size(15.dp), RuntimeTheme.colorScheme.primary)
        Text(
            "上次终端输出快照 (${snapshots.size}) · 回顾/恢复现场",
            style = RuntimeTheme.typography.labelMedium,
            color = RuntimeTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        RuntimeIcon(RuntimeIconName.ChevronRight, Modifier.size(14.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
    }

    if (showDialog) {
        val current = inspecting ?: snapshots.firstOrNull()
        RuntimeAlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("上次终端工作现场 (${snapshots.size})") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (snapshots.size > 1) {
                        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                            snapshots.take(4).forEach { snap ->
                                RuntimeOutlinedButton(
                                    onClick = { inspecting = snap },
                                    enabled = current?.sessionId != snap.sessionId,
                                ) { Text(snap.label) }
                            }
                        }
                    }
                    if (current != null) {
                        val ts = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(current.savedAtMs))
                        Text(
                            "${current.label} · ${current.distroId} · 目录 ${current.workingDirectory} · $ts",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                        val sem = semanticColors()
                        Text(
                            current.tailText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .squircleBackground(sem.terminalSurface, 12.dp)
                                .padding(10.dp),
                            style = RuntimeTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = sem.terminalText,
                        )
                        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                            RuntimeButton(
                                onClick = {
                                    viewModel.reopenFromSnapshot(current)
                                    showDialog = false
                                },
                            ) { Text("在原目录新建会话") }
                            RuntimeTextButton(
                                onClick = {
                                    viewModel.dismissSnapshot(current.sessionId)
                                    if (snapshots.size <= 1) showDialog = false
                                    else inspecting = snapshots.firstOrNull { it.sessionId != current.sessionId }
                                },
                            ) { Text("忽略该条") }
                        }
                    }
                }
            },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    viewModel.clearAllSnapshots()
                    showDialog = false
                }) { Text("清空全部") }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { showDialog = false }) { Text("关闭") }
            },
        )
    }
}
