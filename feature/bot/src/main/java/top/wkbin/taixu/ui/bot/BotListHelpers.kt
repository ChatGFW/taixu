package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotRuntimeMode
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSearchBar
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * 轻量紧凑胶囊按钮（约 30dp 高，永不换行，不受弹窗/抽屉内 `LocalRaisedSurface` 50dp 大按钮高度放大影响），
 * 专用于卡片行内、搜索栏旁、横幅右侧等紧凑交互位。
 */
@Composable
internal fun BotCompactPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    leadingIcon: RuntimeIconName? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
) {
    val bg = containerColor ?: if (primary) {
        RuntimeTheme.colorScheme.primary
    } else {
        RuntimeTheme.colorScheme.primary.copy(alpha = 0.12f)
    }
    val fg = contentColor ?: if (primary) {
        RuntimeTheme.colorScheme.onPrimary
    } else {
        RuntimeTheme.colorScheme.primary
    }
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .squircleSurface(bg, cornerRadius = 10.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            RuntimeIcon(leadingIcon, Modifier.size(14.dp), tint = fg)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = text,
            style = RuntimeTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 弹窗/底栏抽屉内的紧凑全宽操作按钮（38dp 适中高度、单行省略不换行）。
 */
@Composable
internal fun BotSheetActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    leadingIcon: RuntimeIconName? = null,
) {
    val bg = if (primary) {
        RuntimeTheme.colorScheme.primary
    } else {
        RuntimeTheme.colorScheme.surfaceContainerHigh
    }
    val fg = if (primary) {
        RuntimeTheme.colorScheme.onPrimary
    } else {
        RuntimeTheme.colorScheme.onSurface
    }
    Box(
        modifier = modifier
            .heightIn(min = 38.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .squircleSurface(bg, cornerRadius = 12.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (leadingIcon != null) {
                RuntimeIcon(leadingIcon, Modifier.size(15.dp), tint = fg)
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun BotSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
) {
    RuntimeSearchBar(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = placeholder ?: stringResource(R.string.fbot_search_placeholder),
        leadingIcon = {
            RuntimeIcon(
                RuntimeIconName.Search,
                Modifier.size(18.dp),
                tint = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BotCapabilitySummary(bot: Bot) {
    val tags = buildList {
        bot.workspacePath?.trim()?.takeIf { it.isNotEmpty() }?.let { path ->
            val leaf = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
            if (leaf.isNotEmpty()) add("📁 $leaf")
        }
        bot.capabilityServerNames?.let { servers ->
            add(if (servers.isEmpty()) "MCP 禁用" else "MCP ${servers.size}")
        }
        if (bot.runtimeMode == BotRuntimeMode.EXTERNAL) add("⚡ 外部运行时")
    }
    if (tags.isEmpty()) return
    val tagBg = RuntimeTheme.colorScheme.primary.copy(alpha = 0.09f)
    val tagInk = RuntimeTheme.colorScheme.primary
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 2.dp),
    ) {
        tags.forEach { label ->
            Text(
                text = label,
                style = RuntimeTheme.typography.labelSmall,
                color = tagInk,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .squircleBackground(tagBg, cornerRadius = 6.dp)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
internal fun BotInboxBanner(
    inboxState: BotUnifiedInboxState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (inboxState.totalCount <= 0) return
    val sem = semanticColors()
    val summary = buildList {
        if (inboxState.approvals.isNotEmpty()) add("${inboxState.approvals.size} 审批")
        if (inboxState.secretRequests.isNotEmpty()) add("${inboxState.secretRequests.size} 密钥")
        if (inboxState.blockedAssignments.isNotEmpty()) add("${inboxState.blockedAssignments.size} 受阻")
    }.joinToString(" · ")

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(sem.warning.copy(alpha = 0.14f), cornerRadius = 13.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RuntimeIcon(RuntimeIconName.Alert, Modifier.size(18.dp), tint = sem.warning)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = stringResource(R.string.fbot_pending_action, inboxState.totalCount),
                style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = RuntimeTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BotCompactPill(
            text = "处理",
            onClick = onClick,
            containerColor = sem.warning.copy(alpha = 0.20f),
            contentColor = RuntimeTheme.colorScheme.onSurface,
        )
    }
}
