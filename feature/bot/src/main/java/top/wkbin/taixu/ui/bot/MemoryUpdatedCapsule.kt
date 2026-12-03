package top.wkbin.taixu.ui.bot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.wkbin.taixu.core.model.bot.MemoryUpdateEvent
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * 借鉴 DS-Bot 的顶栏记忆胶囊：后台 Memory Review 或记忆工具提交更新时，
 * 在顶栏下方短暂展示「记忆已更新」，点击可直达记忆面板，超时后自动收起。
 */
@Composable
internal fun MemoryUpdatedCapsule(
    event: MemoryUpdateEvent?,
    onDismiss: () -> Unit,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(event?.timestamp) {
        if (event != null) {
            delay(5_500L)
            onDismiss()
        }
    }
    AnimatedVisibility(
        visible = event != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        val current = event ?: return@AnimatedVisibility
        RuntimeCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(runtimeContentPadding(top = 6.dp, bottom = 2.dp))
                .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
            containerColor = RuntimeTheme.colorScheme.secondaryContainer,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuntimeIcon(
                    RuntimeIconName.Brain,
                    modifier = Modifier.size(16.dp),
                    tint = RuntimeTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.fbot_memory_updated_capsule, current.summary),
                    style = RuntimeTheme.typography.labelMedium,
                    color = RuntimeTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
