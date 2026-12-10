package top.wkbin.taixu.ui.chat

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * 大窗底栏单排：返回 / 主页 + 右侧操作区（接管/继续/主屏/重启/关闭等）。
 * 去掉最近任务键，避免与系统手势栏抢语义。
 */
@Composable
internal fun TwinPhoneChromeBar(
    onInjectKey: (keyCode: Int) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .squircleSurface(
                color = RuntimeTheme.colorScheme.surfaceContainerHigh,
                cornerRadius = 28.dp,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RuntimeIconButton(
            onClick = { onInjectKey(KeyEvent.KEYCODE_BACK) },
            modifier = Modifier.size(40.dp),
            contentDescription = "返回",
        ) {
            RuntimeIcon(RuntimeIconName.Back, Modifier.size(22.dp), RuntimeTheme.colorScheme.onSurface)
        }
        RuntimeIconButton(
            onClick = { onInjectKey(KeyEvent.KEYCODE_HOME) },
            modifier = Modifier.size(40.dp),
            contentDescription = "主页",
        ) {
            RuntimeIcon(RuntimeIconName.Home, Modifier.size(22.dp), RuntimeTheme.colorScheme.onSurface)
        }
        actions()
    }
}

/** 空闲态用户自主控制按钮：到主屏继续 / 重启后台屏 / 关闭后台屏。 */
@Composable
internal fun TwinPhoneIdleControls(
    onMoveToMain: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier = if (compact) {
            modifier.padding(start = 4.dp)
        } else {
            modifier
                .fillMaxWidth()
                .squircleSurface(
                    color = RuntimeTheme.colorScheme.surfaceContainerHigh,
                    cornerRadius = 28.dp,
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        RuntimeTextButton(onClick = onMoveToMain) { Text("到主屏") }
        RuntimeIconButton(
            onClick = onRestart,
            modifier = Modifier.size(38.dp),
            contentDescription = "重启后台屏",
        ) {
            RuntimeIcon(RuntimeIconName.Refresh, Modifier.size(20.dp), RuntimeTheme.colorScheme.onSurface)
        }
        RuntimeIconButton(
            onClick = onClose,
            modifier = Modifier.size(38.dp),
            contentDescription = "关闭后台屏",
        ) {
            RuntimeIcon(RuntimeIconName.PowerSettingsNew, Modifier.size(20.dp), RuntimeTheme.colorScheme.error)
        }
    }
}
