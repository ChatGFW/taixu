package top.wkbin.taixu.ui.bot

import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import top.wkbin.taixu.ui.components.fullWidthItem
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.MarketBotItem
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSearchBar
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.StatusBadge

import top.wkbin.taixu.harness.bot.market.GroupTeamTemplates
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MarketList(
    items: List<MarketBotItem>,
    installedNames: Set<String>,
    installingId: String?,
    onInstall: (MarketBotItem) -> Unit,
    onImportTeam: (String) -> Unit,
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
    header: (@Composable () -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var department by rememberSaveable { mutableStateOf("") }
    val templates = remember(query, department) {
        if (department.isNotBlank() && department != TEAM_DEPARTMENT) emptyList()
        else GroupTeamTemplates.all.filter { query.isBlank() || it.name.contains(query.trim(), true) || it.description.contains(query.trim(), true) }
    }
    val departments = remember(items) { items.mapNotNull { it.departmentName }.distinct() }
    val marketNameById = remember(items) { items.associate { it.id to it.name } }
    val filtered = remember(items, query, department) {
        val term = query.trim()
        items.filter { item ->
            (department.isBlank() || item.departmentName == department) &&
                (term.isBlank() || item.name.contains(term, true) ||
                    item.role.contains(term, true) || item.description.contains(term, true))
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
        fullWidthItem(key = "market-controls") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuntimeSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.fbot_market_search),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RuntimeFilterChip(
                        selected = department.isBlank(),
                        onClick = { department = "" },
                        label = { Text(stringResource(R.string.fbot_market_all)) },
                    )
                    RuntimeFilterChip(selected = department == TEAM_DEPARTMENT, onClick = { department = TEAM_DEPARTMENT },
                        label = { Text(stringResource(R.string.fbot_market_team_templates)) })
                    departments.forEach { name ->
                        RuntimeFilterChip(
                            selected = department == name,
                            onClick = { department = name },
                            label = { Text(name) },
                        )
                    }
                }
            }
        }
        if (templates.isNotEmpty()) fullWidthItem(key = "team-templates-title") { RuntimeSectionTitle(stringResource(R.string.fbot_market_team_templates)) }
        items(templates, key = { "team:${it.id}" }) { template ->
            RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            template.name,
                            style = RuntimeTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        StatusBadge(stringResource(R.string.fbot_market_team_meta, template.members.size))
                    }
                    Text(
                        template.description,
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        template.members.take(5).forEach { m ->
                            val memberLabel = m.name ?: marketNameById[m.marketId] ?: m.key
                            Text(
                                text = memberLabel,
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.primary,
                                modifier = Modifier
                                    .squircleBackground(
                                        RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f),
                                        cornerRadius = 6.dp,
                                    )
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (template.members.size > 5) {
                            Text(
                                text = "+${template.members.size - 5}",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "一键创建全编制成员与群规",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        BotCompactPill(
                            text = stringResource(R.string.fbot_market_import_whole_team),
                            enabled = installingId == null,
                            primary = true,
                            onClick = { onImportTeam(template.id) },
                        )
                    }
                }
            }
        }
        if (filtered.isNotEmpty()) fullWidthItem(key = "individual-members-title") { RuntimeSectionTitle(stringResource(R.string.fbot_market_individual_members)) }
        if (filtered.isEmpty() && templates.isEmpty()) {
            fullWidthItem(key = "market-empty") {
                EmptyPanel(
                    icon = RuntimeIconName.Extension,
                    title = stringResource(R.string.fbot_tab_market),
                    description = stringResource(R.string.fbot_market_empty),
                )
            }
        }
        items(filtered, key = { it.id }) { item ->
            val installed = item.name in installedNames
            RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BotAvatar(seed = item.avatarSeed ?: item.name, colorHex = item.colorHex, size = 48.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                item.name,
                                style = RuntimeTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (installed) StatusBadge(stringResource(R.string.fbot_market_installed))
                        }
                        Text(
                            item.role,
                            style = RuntimeTheme.typography.labelMedium,
                            color = RuntimeTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                        Text(
                            item.description,
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.stars > 0 || item.downloadCount > 0) {
                            Text(
                                stringResource(R.string.fbot_market_stats, item.stars, item.downloadCount),
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                item.author,
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(R.string.fbot_market_install_hint),
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BotCompactPill(
                        text = stringResource(
                            when {
                                installed -> R.string.fbot_market_installed
                                installingId == item.id -> R.string.fbot_installing
                                else -> R.string.fbot_install
                            },
                        ),
                        enabled = installingId == null && !installed,
                        primary = !installed,
                        onClick = { onInstall(item) },
                    )
                }
            }
        }
    }
}


private const val TEAM_DEPARTMENT = "__team_templates__"
