package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotMemberGroup
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.components.fullWidthItem
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun BotList(
    bots: List<Bot>,
    modelProfiles: List<AiModelEntity>?,
    memberGroups: List<BotMemberGroup>,
    sessionStates: Map<String, SessionRunState> = emptyMap(),
    inboxState: BotUnifiedInboxState = BotUnifiedInboxState(),
    selectedGroupId: String?,
    onSelectGroup: (String?) -> Unit,
    onManageGroups: () -> Unit,
    onOpenBot: (String) -> Unit,
    onChatBot: (Bot) -> Unit = { onOpenBot(it.id) },
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
    header: (@Composable () -> Unit)? = null,
) {
    val chief = remember(bots, selectedGroupId) {
        if (selectedGroupId == null) bots.firstOrNull { it.isMainBot } else null
    }
    val visibleBots = remember(bots, memberGroups, selectedGroupId, chief) {
        val memberIds = selectedGroupId?.let { id -> memberGroups.firstOrNull { it.id == id } }
            ?.memberIds
            ?.toSet()
        val filtered = if (memberIds == null) bots else bots.filter { it.id in memberIds }
        if (chief != null) filtered.filterNot { it.id == chief.id } else filtered
    }
    val attentionBotIds = remember(inboxState) {
        buildSet {
            inboxState.approvals.mapNotNullTo(this) { it.botId }
            inboxState.secretRequests.mapNotNullTo(this) { it.requestedByBotId ?: it.scopeBotId }
            inboxState.blockedAssignments.mapTo(this) { it.botId }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        modifier = Modifier.fillMaxSize().runtimeListScrollEffects(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) fullWidthItem(key = "screen-header") { header() }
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
        if (chief != null) {
            fullWidthItem(key = "chief-hero:${chief.id}") {
                ChiefHeroCard(
                    chief = chief,
                    modelProfiles = modelProfiles,
                    running = sessionStates[chief.sessionId] == SessionRunState.RUNNING,
                    needsAttention = chief.id in attentionBotIds ||
                        sessionStates[chief.sessionId] == SessionRunState.WAITING_APPROVAL,
                    onChat = { onChatBot(chief) },
                    onSettings = { onOpenBot(chief.id) },
                )
            }
        }
        if (visibleBots.isEmpty() && chief == null) {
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
            val state = sessionStates[bot.sessionId]
            val running = state == SessionRunState.RUNNING
            val attention = bot.id in attentionBotIds || state == SessionRunState.WAITING_APPROVAL
            RuntimeCard(onClick = { onChatBot(bot) }, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BotAvatar(bot, 52.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                bot.name,
                                style = RuntimeTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (bot.isMainBot) StatusBadge(stringResource(R.string.fbot_main_bot))
                            if (bot.isPrivate) StatusBadge(stringResource(R.string.fbot_private_badge))
                            if (attention) {
                                StatusBadge(stringResource(R.string.fbot_state_attention))
                            } else if (running) {
                                StatusBadge(stringResource(R.string.fbot_state_running))
                            }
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
                    RuntimeIconButton(
                        onClick = { onOpenBot(bot.id) },
                        contentDescription = stringResource(R.string.fbot_bot_settings),
                    ) {
                        RuntimeIcon(
                            RuntimeIconName.Settings,
                            Modifier.size(19.dp),
                            tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChiefHeroCard(
    chief: Bot,
    modelProfiles: List<AiModelEntity>?,
    running: Boolean,
    needsAttention: Boolean,
    onChat: () -> Unit,
    onSettings: () -> Unit,
) {
    RuntimeCard(onClick = onChat, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BotAvatar(chief, 56.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            chief.name,
                            style = RuntimeTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StatusBadge(stringResource(R.string.fbot_main_bot))
                        if (needsAttention) {
                            StatusBadge(stringResource(R.string.fbot_state_attention))
                        } else if (running) {
                            StatusBadge(stringResource(R.string.fbot_state_running))
                        }
                    }
                    Text(
                        chief.role,
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BotModelSummary(chief, modelProfiles)
                }
                RuntimeIconButton(
                    onClick = onSettings,
                    contentDescription = stringResource(R.string.fbot_bot_settings),
                ) {
                    RuntimeIcon(RuntimeIconName.Settings, Modifier.size(20.dp), tint = RuntimeTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.fbot_chief_hero_hint),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                RuntimeButton(onClick = onChat) {
                    RuntimeIcon(RuntimeIconName.Chat, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.fbot_chief_chat_now))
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
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
    header: (@Composable () -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        modifier = Modifier.fillMaxSize().runtimeListScrollEffects(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) fullWidthItem(key = "screen-header") { header() }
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
    Column(
        modifier = Modifier
            .size(52.dp)
            .squircleBackground(color.copy(alpha = 0.12f), cornerRadius = 14.dp),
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
