package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.runtime.RuntimeSafeModePolicy
import top.wkbin.taixu.runtime.RuntimeSafeModeTracker
import top.wkbin.taixu.runtime.SafeModeSnapshot
import top.wkbin.taixu.runtime.SafeModeState
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

class SafeModeViewModel(
    private val tracker: RuntimeSafeModeTracker,
) : ViewModel() {
    val snapshot: StateFlow<SafeModeSnapshot> = tracker.snapshot

    fun tryExitSafeMode() {
        tracker.tryExitSafeMode()
    }

    fun enterSafeMode() {
        tracker.enterSafeMode()
    }

    fun reset() {
        tracker.reset()
    }
}

@Composable
internal fun SafeModeStatusSection(
    viewModel: SafeModeViewModel? = previewOrNull { koinViewModel() },
) {
    val snap by viewModel?.snapshot?.collectAsStateWithLifecycle() ?: previewStateOf(SafeModeSnapshot())
    val badge = when (snap.state) {
        SafeModeState.OFF -> "正常运行"
        SafeModeState.ON -> "救援模式 ON"
        SafeModeState.PROBATION -> "观察期 PROBATION"
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RuntimeSectionTitle("沙箱崩溃自愈与救援模式")
        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "SafeMode 保护状态",
                        modifier = Modifier.weight(1f),
                        style = RuntimeTheme.typography.titleSmall,
                    )
                    StatusBadge(badge)
                }
                Text(
                    snap.notice ?: when (snap.state) {
                        SafeModeState.OFF -> "外部强杀（KILLED）不扣减信誉分并走指数退避恢复；连续启动/早期内部崩溃达 ${RuntimeSafeModePolicy.STRIKE_LIMIT} 次自动转入救援模式。"
                        SafeModeState.ON -> "沙箱已进入救援模式，仅保留基础核心能力。"
                        SafeModeState.PROBATION -> "正在正常模式观察期，稳定运行 120 秒后自动解除计数。"
                    },
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                val lastKind = snap.lastKind
                if (lastKind != null || snap.strikes > 0) {
                    Text(
                        buildString {
                            append("异常计数：${snap.strikes}/${RuntimeSafeModePolicy.STRIKE_LIMIT}")
                            lastKind?.let { append(" · 最近归因：${it.wire}") }
                            snap.lastExitCode?.let { append(" (exit=$it)") }
                        },
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    snap.lastSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Text(
                            summary,
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.error,
                        )
                    }
                }
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    when (snap.state) {
                        SafeModeState.ON -> {
                            RuntimeButton(onClick = { viewModel?.tryExitSafeMode() }) { Text("进入观察期") }
                            RuntimeTextButton(onClick = { viewModel?.reset() }) { Text("重置计数") }
                        }
                        SafeModeState.PROBATION -> {
                            RuntimeOutlinedButton(onClick = { viewModel?.enterSafeMode() }) { Text("切回救援") }
                            RuntimeTextButton(onClick = { viewModel?.reset() }) { Text("重置计数") }
                        }
                        SafeModeState.OFF -> {
                            if (snap.strikes > 0 || snap.lastKind != null) {
                                RuntimeTextButton(onClick = { viewModel?.reset() }) { Text("清除故障记录") }
                            } else {
                                RuntimeOutlinedButton(onClick = { viewModel?.enterSafeMode() }) { Text("手动进入救援") }
                            }
                        }
                    }
                }
            }
        }
    }
}
