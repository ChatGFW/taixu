package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.harness.skill.PhoneSkillRecord
import top.wkbin.taixu.harness.skill.PhoneSkillState
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun ConnectorGridTile(
    item: BotConnectorLiveStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeColor = remember(item.spec.badgeColorHex) {
        runCatching { Color(android.graphics.Color.parseColor(item.spec.badgeColorHex)) }
            .getOrNull()
    } ?: RuntimeTheme.colorScheme.primary

    val statusLabel = when {
        item.oauthAuthorized -> "OAuth 已授权"
        item.secretConfigured || item.mcpEnabled -> "API 已连接"
        item.webLoggedIn -> "网页已登录"
        else -> item.spec.summary
    }

    RuntimeCard(
        onClick = onClick,
        containerColor = if (item.isConnected) {
            RuntimeTheme.colorScheme.primary.copy(alpha = 0.07f)
        } else {
            RuntimeTheme.colorScheme.surfaceContainerLow
        },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .squircleBackground(badgeColor.copy(alpha = 0.15f), cornerRadius = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item.spec.badgeText,
                    style = RuntimeTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.spec.name,
                    style = RuntimeTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLabel,
                    style = RuntimeTheme.typography.labelSmall,
                    color = if (item.isConnected) {
                        RuntimeTheme.colorScheme.primary
                    } else {
                        RuntimeTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BotCompactPill(
                text = if (item.isConnected) "已连接" else "连接",
                primary = !item.isConnected,
                onClick = onClick,
            )
        }
    }
}

@Composable
internal fun PhoneSkillRowCard(
    skill: PhoneSkillRecord,
    onAccept: () -> Unit,
    onDisable: () -> Unit,
) {
    RuntimeCard(
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        skill.displayName,
                        style = RuntimeTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StatusBadge(skill.state.name)
                }
                Text(
                    skill.description,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (skill.state == PhoneSkillState.DRAFT) {
                BotCompactPill(text = "启用", primary = true, onClick = onAccept)
            } else if (skill.state != PhoneSkillState.DISABLED) {
                BotCompactPill(text = "停用", onClick = onDisable)
            }
        }
    }
}
