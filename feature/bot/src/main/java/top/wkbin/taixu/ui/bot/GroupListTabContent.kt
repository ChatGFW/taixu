package top.wkbin.taixu.ui.bot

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
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.fullWidthItem
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun GroupList(
    groups: List<GroupChat>,
    adminName: (String) -> String,
    onOpenGroup: (String) -> Unit,
    onDeleteGroup: (GroupChat) -> Unit,
    onOpenStudio: (String) -> Unit = onOpenGroup,
    onImportTeam: (() -> Unit)? = null,
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = 96.dp),
    header: (@Composable () -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val filtered = remember(groups, term) {
        if (term.isEmpty()) groups
        else groups.filter {
            it.name.contains(term, ignoreCase = true) ||
                it.description.contains(term, ignoreCase = true) ||
                adminName(it.adminBotId).contains(term, ignoreCase = true)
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
        if (groups.size > 2 || query.isNotEmpty()) {
            fullWidthItem(key = "group-search") {
                BotSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "搜索群聊名称、说明或主控…",
                )
            }
        }
        if (groups.isEmpty()) {
            fullWidthItem(key = "empty-groups") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EmptyPanel(
                        icon = RuntimeIconName.Chat,
                        title = stringResource(R.string.fbot_empty_groups_title),
                        description = stringResource(R.string.fbot_empty_groups_hint),
                    )
                    if (onImportTeam != null) {
                        BotCompactPill(
                            text = stringResource(R.string.fbot_team_import),
                            leadingIcon = RuntimeIconName.Extension,
                            primary = true,
                            onClick = onImportTeam,
                        )
                    }
                }
            }
        }
        items(filtered, key = { it.id }) { group ->
            val admin = adminName(group.adminBotId).ifBlank { "—" }
            RuntimeCard(onClick = { onOpenGroup(group.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BotGroupBadge(group.name)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                group.name,
                                style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (group.description.isNotBlank()) {
                                Text(
                                    group.description,
                                    style = RuntimeTheme.typography.bodySmall,
                                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        RuntimeIconMenu(
                            entries = listOf(
                                DropdownEntry(
                                    items = listOf(
                                        DropdownItem(
                                            text = "进入群聊对话",
                                            icon = { mod -> RuntimeIcon(RuntimeIconName.Chat, mod.size(20.dp)) },
                                            onClick = { onOpenGroup(group.id) },
                                        ),
                                        DropdownItem(
                                            text = stringResource(R.string.fbot_delete),
                                            icon = { mod -> RuntimeIcon(RuntimeIconName.Trash, mod.size(20.dp), RuntimeTheme.colorScheme.error) },
                                            onClick = { onDeleteGroup(group) },
                                        ),
                                    ),
                                ),
                            ),
                        ) {
                            RuntimeIcon(
                                RuntimeIconName.More,
                                Modifier.size(20.dp),
                                tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.fbot_group_admin, admin),
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .squircleBackground(
                                    RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f),
                                    cornerRadius = 6.dp,
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                        BotCompactPill(
                            text = "工作室",
                            leadingIcon = RuntimeIconName.Workspace,
                            onClick = { onOpenStudio(group.id) },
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
            .size(46.dp)
            .squircleBackground(color.copy(alpha = 0.12f), cornerRadius = 13.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            name.take(1).ifBlank { "群" },
            style = RuntimeTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1,
        )
    }
}
