package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.wkbin.taixu.ui.theme.chatSoftDropShadow
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun ChatJumpLatestFab(
    visible: Boolean,
    unseen: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    Box(modifier = modifier) {
        Surface(
            color = RuntimeTheme.colorScheme.surfaceContainer,
            shape = CircleShape,
            modifier = Modifier.chatSoftDropShadow(CircleShape),
        ) {
            RuntimeIconButton(
                onClick = onClick,
                contentDescription = if (unseen > 0) {
                    stringResource(R.string.fbot_unseen_count, unseen)
                } else {
                    stringResource(R.string.fbot_jump_latest)
                },
            ) {
                RuntimeIcon(RuntimeIconName.ChevronDown, Modifier.size(18.dp))
            }
        }
        if (unseen > 0) {
            Surface(
                color = RuntimeTheme.colorScheme.primary,
                shape = CircleShape,
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                Text(
                    text = if (unseen > 99) "99+" else "$unseen",
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
    }
}
