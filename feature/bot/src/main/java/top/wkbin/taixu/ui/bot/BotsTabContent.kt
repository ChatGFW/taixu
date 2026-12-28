package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.core.model.bot.BotMemberGroup
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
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
    groupCount: Int = 0,
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
    header: (@Composable () -> Unit)? = null,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val term = searchQuery.trim()
    val chief = remember(bots, selectedGroupId, term) {
        if (selectedGroupId == null && term.isEmpty()) bots.firstOrNull { it.isMainBot } else null
    }
    val visibleBots = remember(bots, memberGroups, selectedGroupId, chief, term) {
        val memberIds = selectedGroupId?.let { id -> memberGroups.firstOrNull { it.id == id } }
            ?.memberIds
            ?.toSet()
        val byGroup = if (memberIds == null) bots else bots.filter { it.id in memberIds }
        val byQuery = if (term.isEmpty()) {
            byGroup
        } else {
            byGroup.filter {
                it.name.contains(term, ignoreCase = true) ||
                    it.role.contains(term, ignoreCase = true) ||
                    it.workspacePath.orEmpty().contains(term, ignoreCase = true)
            }
        }
        if (chief != null) byQuery.filterNot { it.id == chief.id } else byQuery
    }
    val attentionBotIds = remember(inboxState) {
        buildSet {
            inboxState.approvals.mapNotNullTo(this) { it.botId }
            inboxState.secretRequests.mapNotNullTo(this) { it.requestedByBotId ?: it.scopeBotId }
            inboxState.blockedAssignments.mapTo(this) { it.botId }
        }
    }
    val activeBotCount = remember(bots, sessionStates) {
        bots.count { sessionStates[it.sessionId] == SessionRunState.RUNNING }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(340.dp),
        modifier = Modifier.fillMaxSize().runtimeListScrollEffects(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) fullWidthItem(key = "screen-header") { header() }
        if (bots.size > 2 || searchQuery.isNotEmpty()) {
            fullWidthItem(key = "bot-search") {
                BotSearchField(query = searchQuery, onQueryChange = { searchQuery = it })
            }
        }
        if (memberGroups.isNotEmpty()) {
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
                                label = { Text("${group.name} (${group.memberIds.size})") },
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
        }
        if (chief != null) {
            fullWidthItem(key = "chief-hero:${chief.id}") {
                ChiefHeroCard(
                    chief = chief,
                    totalBots = bots.size,
                    groupCount = groupCount,
                    activeBotCount = activeBotCount,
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
            val avatarState = when {
                attention -> BotAvatarState.BLOCKED
                running -> BotAvatarState.EXECUTING
                else -> BotAvatarState.IDLE
            }
            RuntimeCard(onClick = { onChatBot(bot) }, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BotAvatar(bot, 52.dp, active = running || attention, state = avatarState)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                bot.name,
                                style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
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
                        BotCapabilitySummary(bot)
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
    totalBots: Int,
    groupCount: Int,
    activeBotCount: Int,
    modelProfiles: List<AiModelEntity>?,
    running: Boolean,
    needsAttention: Boolean,
    onChat: () -> Unit,
    onSettings: () -> Unit,
) {
    val avatarState = when {
        needsAttention -> BotAvatarState.BLOCKED
        running -> BotAvatarState.EXECUTING
        else -> BotAvatarState.IDLE
    }
    RuntimeCard(onClick = onChat, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BotAvatar(chief, 58.dp, active = running || needsAttention, state = avatarState)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            chief.name,
                            style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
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
                    BotCapabilitySummary(chief)
                }
                RuntimeIconButton(
                    onClick = onSettings,
                    contentDescription = stringResource(R.string.fbot_bot_settings),
                ) {
                    RuntimeIcon(
                        RuntimeIconName.Settings,
                        Modifier.size(20.dp),
                        tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(
                        RuntimeTheme.colorScheme.surfaceContainerHigh,
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = buildString {
                            append("在岗 $totalBots 位")
                            if (groupCount > 0) append(" · 群组 $groupCount")
                            if (activeBotCount > 0) append(" · $activeBotCount 运行中")
                        },
                        style = RuntimeTheme.typography.labelMedium,
                        color = RuntimeTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.fbot_chief_hero_hint),
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BotCompactPill(
                    text = stringResource(R.string.fbot_chief_chat_now),
                    leadingIcon = RuntimeIconName.Chat,
                    primary = true,
                    onClick = onChat,
                )
            }
        }
    }
}
