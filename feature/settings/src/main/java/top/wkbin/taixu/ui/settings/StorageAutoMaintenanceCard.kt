package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeSwitchPreference
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

@Immutable
data class StorageAutoMaintenanceUiState(
    val enabled: Boolean = false,
    val onlyCharging: Boolean = true,
    val lastRunSummary: String = "",
)

/** 低打扰周期存储自动维护设置卡（默认关闭，仅处理零业务副作用残留）。 */
@Composable
internal fun StorageAutoMaintenanceCard(
    state: StorageAutoMaintenanceUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleOnlyCharging: (Boolean) -> Unit,
) = SettingsDetailCard(Modifier.fillMaxWidth()) {
    RuntimeSwitchPreference(
        title = "每日自动维护（低打扰）",
        summary = "后台仅清理死进程 PRoot 残留、超 7 天归档日志与浏览器截图、到期回收站批次；不删构建与依赖缓存",
        checked = state.enabled,
        onCheckedChange = onToggleEnabled,
        insideMargin = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
    )
    if (state.enabled) {
        RuntimeSwitchPreference(
            title = "仅充电时运行",
            summary = "避免低电量后台唤醒；若有活动终端或任务运行会自动退避",
            checked = state.onlyCharging,
            onCheckedChange = onToggleOnlyCharging,
            insideMargin = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
        )
    }
    if (state.lastRunSummary.isNotBlank()) {
        Text(
            state.lastRunSummary,
            style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
    }
}
