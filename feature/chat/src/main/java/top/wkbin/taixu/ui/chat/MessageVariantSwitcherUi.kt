package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.session.MessageVariantSwitcher
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/** 消息级候选切换行（DeepSeek 风格 ‹ i / n ›）：图标 + 等宽数字对齐，不是分支。 */
@Composable
internal fun MessageVariantSwitcherRow(
    switcher: MessageVariantSwitcher,
    onSwitch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        VariantArrow(
            chevron = RuntimeIconName.ChevronRight,
            mirrored = true,
            enabled = switcher.prevRootId != null,
            contentDescription = stringResource(R.string.chat_variant_prev),
            onClick = { switcher.prevRootId?.let(onSwitch) },
        )
        Text(
            text = "${switcher.index} / ${switcher.count}",
            modifier = Modifier.widthIn(min = 44.dp),
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            color = RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
        )
        VariantArrow(
            chevron = RuntimeIconName.ChevronRight,
            mirrored = false,
            enabled = switcher.nextRootId != null,
            contentDescription = stringResource(R.string.chat_variant_next),
            onClick = { switcher.nextRootId?.let(onSwitch) },
        )
    }
}

@Composable
private fun VariantArrow(
    chevron: RuntimeIconName,
    mirrored: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val tint = RuntimeTheme.colorScheme.onSurfaceVariant
    RuntimeIconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
        enabled = enabled,
        contentDescription = contentDescription,
    ) {
        RuntimeIcon(
            name = chevron,
            modifier = Modifier
                .size(16.dp)
                .rotate(if (mirrored) 180f else 0f),
            tint = if (enabled) tint.copy(alpha = 0.8f) else tint.copy(alpha = 0.25f),
            weight = top.wkbin.taixu.ui.components.RuntimeIconWeights.Medium,
        )
    }
}
