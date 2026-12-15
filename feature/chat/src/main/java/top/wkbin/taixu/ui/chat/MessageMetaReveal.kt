package top.wkbin.taixu.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/** 去掉重复厂商前缀（如 `deepseek/deepseek-v3` -> `deepseek-v3`），让气泡脚注更紧凑。 */
internal fun simplifyModelLabel(modelId: String?): String? {
    val clean = modelId?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val slashIdx = clean.indexOf('/')
    if (slashIdx <= 0 || slashIdx == clean.lastIndex) return clean
    val vendor = clean.substring(0, slashIdx).lowercase()
    val model = clean.substring(slashIdx + 1)
    return if (model.lowercase().startsWith(vendor)) model else clean
}

internal fun formatMessageMetaLine(
    createdAt: Long,
    modelId: String?,
    totalMs: Long?,
    formatTime: (Long) -> String = { ts ->
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ts))
    },
): String = buildList {
    if (createdAt > 0L) add(formatTime(createdAt))
    simplifyModelLabel(modelId)?.let { add(it) }
    totalMs?.takeIf { it > 0L }?.let { ms ->
        add(if (ms >= 1000L) String.format(Locale.US, "%.1fs", ms / 1000.0) else "${ms}ms")
    }
}.joinToString(" · ")

/**
 * 轻点消息边缘/容器空白区即可原地展开或收起发送时间、模型名与耗时（不干扰正文选词、长按和链接点击）。
 */
@Composable
internal fun MessageMetaRevealBox(
    messageId: String,
    createdAt: Long,
    alignEnd: Boolean,
    modelId: String? = null,
    totalMs: Long? = null,
    content: @Composable () -> Unit,
) {
    var revealed by rememberSaveable(messageId) { mutableStateOf(false) }
    val timeFormatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    val metaLine = remember(createdAt, modelId, totalMs) {
        formatMessageMetaLine(createdAt, modelId, totalMs) { ts -> timeFormatter.format(Date(ts)) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { revealed = !revealed },
            ),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        content()
        AnimatedVisibility(visible = revealed && metaLine.isNotEmpty()) {
            Text(
                text = metaLine,
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
            )
        }
    }
}
