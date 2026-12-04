package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun BotDirectEmptyHero(
    bot: Bot?,
    busy: Boolean,
    contentPadding: PaddingValues,
    onSendStarter: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (bot == null) return@Column
        BotAvatar(bot, 74.dp, active = busy)
        Spacer(Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(bot.name, style = RuntimeTheme.typography.titleLarge)
            if (bot.isMainBot) StatusBadge(stringResource(R.string.fbot_main_bot))
            if (bot.isPrivate) StatusBadge(stringResource(R.string.fbot_private_badge))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            bot.role,
            style = RuntimeTheme.typography.bodyMedium,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        BotCapabilitySummary(bot)
        Spacer(Modifier.height(20.dp))

        val starters = if (bot.isMainBot) {
            listOf(
                stringResource(R.string.fbot_dm_empty_chief_1),
                stringResource(R.string.fbot_dm_empty_chief_2),
            )
        } else {
            listOf(
                stringResource(R.string.fbot_dm_empty_member_1),
                "结合你的「${bot.role}」专长，告诉我你可以帮我完成哪些具体任务？",
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            starters.forEach { starter ->
                RuntimeCard(
                    onClick = { onSendStarter(starter) },
                    containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RuntimeIcon(
                            RuntimeIconName.Sparkles,
                            Modifier.size(18.dp),
                            tint = RuntimeTheme.colorScheme.primary,
                        )
                        Text(
                            starter,
                            style = RuntimeTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        RuntimeIcon(
                            RuntimeIconName.ArrowUp,
                            Modifier.size(16.dp),
                            tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BotDirectApprovalBanner(
    count: Int,
    toolHint: String?,
    onClick: () -> Unit,
) {
    val sem = semanticColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .squircleSurface(sem.warning.copy(alpha = 0.14f), cornerRadius = 14.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RuntimeIcon(RuntimeIconName.Alert, Modifier.size(18.dp), tint = sem.warning)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.fbot_pending_action, count),
                style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            if (!toolHint.isNullOrBlank()) {
                Text(
                    text = toolHint,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = "去处理",
            style = RuntimeTheme.typography.labelMedium,
            color = RuntimeTheme.colorScheme.primary,
        )
    }
}
