package top.wkbin.taixu.ui.bot

import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import top.wkbin.taixu.ui.components.fullWidthItem
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotMemberGroup
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects

@Composable
internal fun BotList(
    bots: List<Bot>,
    modelProfiles: List<AiModelEntity>?,
    memberGroups: List<BotMemberGroup>,
    selectedGroupId: String?,
    onSelectGroup: (String?) -> Unit,
    onManageGroups: () -> Unit,
    onOpenBot: (String) -> Unit,
) {
    val visibleBots = remember(bots, memberGroups, selectedGroupId) {
        val memberIds = selectedGroupId?.let { id -> memberGroups.firstOrNull { it.id == id } }
            ?.memberIds
            ?.toSet()
        if (memberIds == null) bots else bots.filter { it.id in memberIds }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        modifier = Modifier.fillMaxSize().runtimeListScrollEffects(),
        contentPadding = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        fullWidthItem(key = "member-group-filter") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuntimeFilterChip(
                        selected = selectedGroupId == null,
                        onClick = { onSelectGroup(null) },
                        label = { Text(stringResource(R.string.fbot_market_all)) },
                    )
                    memberGroups.forEach { group ->
                        RuntimeFilterChip(
                            selected = selectedGroupId == group.id,
                            onClick = { onSelectGroup(group.id) },
                            label = { Text(group.name) },
                        )
                    }
                }
                RuntimeIconButton(
                    onClick = onManageGroups,
                    contentDescription = stringResource(R.string.fbot_manage_member_groups),
                ) {
                    RuntimeIcon(RuntimeIconName.Tune, Modifier.size(20.dp))
                }
            }
        }
        if (visibleBots.isEmpty()) {
            fullWidthItem(key = "empty-bots") {
                EmptyPanel(
                    icon = RuntimeIconName.Bot,
                    title = stringResource(
                        if (bots.isEmpty()) R.string.fbot_empty_bots_title else R.string.fbot_member_group_filter_empty,
                    ),
                    description = stringResource(
                        if (bots.isEmpty()) R.string.fbot_empty_bots_hint else R.string.fbot_member_group_filter_hint,
                    ),
                )
            }
        }
        items(visibleBots, key = { it.id }) { bot ->
            RuntimeCard(onClick = { onOpenBot(bot.id) }, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BotAvatar(bot, 52.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                bot.name,
                                style = RuntimeTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (bot.isMainBot) StatusBadge(stringResource(R.string.fbot_main_bot))
                        }
                        Text(
                            bot.role,
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BotModelSummary(bot, modelProfiles)
                    }
                    RuntimeIcon(
                        RuntimeIconName.ChevronRight,
                        Modifier.size(18.dp),
                        tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GroupList(
    groups: List<GroupChat>,
    adminName: (String) -> String,
    onOpenGroup: (String) -> Unit,
    onDeleteGroup: (GroupChat) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        modifier = Modifier.fillMaxSize().runtimeListScrollEffects(),
        contentPadding = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (groups.isEmpty()) {
            fullWidthItem(key = "empty-groups") {
                EmptyPanel(
                    icon = RuntimeIconName.Chat,
                    title = stringResource(R.string.fbot_empty_groups_title),
                    description = stringResource(R.string.fbot_empty_groups_hint),
                )
            }
        }
        items(groups, key = { it.id }) { group ->
            RuntimeCard(onClick = { onOpenGroup(group.id) }, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BotGroupBadge(group.name)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            group.name,
                            style = RuntimeTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.fbot_group_admin, adminName(group.adminBotId).ifBlank { "—" }),
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (group.description.isNotBlank()) {
                            Text(
                                group.description,
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    RuntimeIconButton(
                        onClick = { onDeleteGroup(group) },
                        contentDescription = stringResource(R.string.fbot_delete),
                    ) {
                        RuntimeIcon(
                            RuntimeIconName.Trash,
                            Modifier.size(18.dp),
                            tint = RuntimeTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BotGroupBadge(name: String) {
    val color = RuntimeTheme.colorScheme.primary
    RuntimeCard(
        containerColor = color.copy(alpha = 0.12f),
        shape = RuntimeTheme.shapes.medium,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(52.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            RuntimeIcon(RuntimeIconName.Chat, Modifier.size(20.dp), tint = color)
            Text(
                name.take(1),
                style = RuntimeTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}
