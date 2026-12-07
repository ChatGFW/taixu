package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.harness.bot.BotRichViewCodec
import top.wkbin.taixu.harness.bot.BotRichViewPayload
import top.wkbin.taixu.harness.bot.ExtractedBotRichViews
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

internal fun extractBotRichViews(message: GroupMessage): ExtractedBotRichViews =
    BotRichViewCodec.extract(message)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BotRichViewCard(
    payload: BotRichViewPayload,
    onQuickReply: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val sem = semanticColors()
    val headerIcon = remember(payload.kind) {
        when (payload.kind) {
            "metrics" -> RuntimeIconName.Sparkles
            "table" -> RuntimeIconName.Document
            "actions" -> RuntimeIconName.Chat
            else -> RuntimeIconName.Checklist
        }
    }
    RuntimeCard(
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().widthIn(max = 580.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuntimeIcon(headerIcon, Modifier.size(17.dp), tint = RuntimeTheme.colorScheme.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = payload.title,
                        style = RuntimeTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = payload.subtitle
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (payload.metrics.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    payload.metrics.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { metric ->
                                val trend = metric.trend
                                val trendColor = when {
                                    trend == null -> RuntimeTheme.colorScheme.onSurfaceVariant
                                    trend.startsWith("+") || trend.contains("正常") || trend.contains("通过") -> sem.success
                                    trend.startsWith("-") || trend.contains("告警") || trend.contains("异常") -> RuntimeTheme.colorScheme.error
                                    else -> RuntimeTheme.colorScheme.primary
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHigh, cornerRadius = 11.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = metric.label,
                                        style = RuntimeTheme.typography.labelSmall,
                                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.Bottom,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = metric.value,
                                            style = RuntimeTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (trend != null) {
                                            Text(
                                                text = trend,
                                                style = RuntimeTheme.typography.labelSmall,
                                                color = trendColor,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            if (payload.columns.isNotEmpty() || payload.rows.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (payload.columns.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHigh, cornerRadius = 8.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                payload.columns.forEach { col ->
                                    Text(
                                        text = col,
                                        style = RuntimeTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.widthIn(min = 78.dp, max = 200.dp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        payload.rows.forEachIndexed { idx, row ->
                            val bg = if (idx % 2 == 1) {
                                RuntimeTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.42f)
                            } else {
                                RuntimeTheme.colorScheme.surfaceContainerLow
                            }
                            Row(
                                modifier = Modifier
                                    .squircleSurface(bg, cornerRadius = 8.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                row.forEach { cell ->
                                    Text(
                                        text = cell,
                                        style = RuntimeTheme.typography.bodySmall,
                                        modifier = Modifier.widthIn(min = 78.dp, max = 200.dp),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (payload.items.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    payload.items.forEach { kv ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f), cornerRadius = 8.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = kv.key,
                                style = RuntimeTheme.typography.labelMedium,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(0.36f),
                            )
                            Text(
                                text = kv.value,
                                style = RuntimeTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(0.64f),
                            )
                        }
                    }
                }
            }

            if (payload.actions.isNotEmpty() && onQuickReply != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    payload.actions.forEachIndexed { idx, action ->
                        BotCompactPill(
                            text = action,
                            primary = idx == 0,
                            onClick = { onQuickReply(action) },
                        )
                    }
                }
            }
        }
    }
}
