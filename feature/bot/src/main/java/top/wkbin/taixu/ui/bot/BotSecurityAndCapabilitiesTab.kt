package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotCapabilityTier
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun BotSecurityAndCapabilitiesTab(
    bot: Bot,
    busy: Boolean,
    mcpServers: List<McpServerConfig>,
    onSaveSecurity: (
        capabilityServerNames: List<String>?,
        capabilityToolNames: Map<String, List<String>>,
        capabilityExpiresAt: Long?,
        capabilityCatalogNames: List<String>,
        isPrivate: Boolean,
        workspacePath: String,
        approvalMode: String?,
    ) -> Unit,
    secretsPanel: (@Composable () -> Unit)? = null,
    externalRuntime: (@Composable () -> Unit)? = null,
    onOpenConnectors: (() -> Unit)? = null,
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
    header: (@Composable () -> Unit)? = null,
) {
    var capabilities by remember(bot.id) { mutableStateOf(bot.capabilityServerNames) }
    var capabilityTools by remember(bot.id) { mutableStateOf(bot.capabilityToolNames) }
    var capabilityExpiry by remember(bot.id, bot.capabilityExpiresAt) { mutableStateOf(bot.capabilityExpiresAt) }
    var capabilityCatalog by remember(bot.id, bot.capabilityCatalogNames) { mutableStateOf(bot.capabilityCatalogNames) }
    var isPrivate by remember(bot.id, bot.isPrivate) { mutableStateOf(bot.isPrivate) }
    var workspacePath by remember(bot.id, bot.workspacePath) { mutableStateOf(bot.workspacePath.orEmpty()) }
    var approvalMode by remember(bot.id, bot.approvalMode) { mutableStateOf(bot.approvalMode) }
    var showAdvanced by rememberSaveable(bot.id) { mutableStateOf(false) }

    LaunchedEffect(
        bot.capabilityServerNames,
        bot.capabilityToolNames,
        bot.capabilityExpiresAt,
        bot.capabilityCatalogNames,
        bot.isPrivate,
        bot.workspacePath,
        bot.approvalMode,
    ) {
        capabilities = bot.capabilityServerNames
        capabilityTools = bot.capabilityToolNames
        capabilityExpiry = bot.capabilityExpiresAt
        capabilityCatalog = bot.capabilityCatalogNames
        isPrivate = bot.isPrivate
        workspacePath = bot.workspacePath.orEmpty()
        approvalMode = bot.approvalMode
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(RuntimeSpacing.cardGap),
    ) {
        header?.invoke()

        if (onOpenConnectors != null) {
            RuntimeCard(onClick = onOpenConnectors, modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RuntimeIcon(
                        RuntimeIconName.Extension,
                        Modifier.size(22.dp),
                        tint = RuntimeTheme.colorScheme.primary,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "应用连接器与网页授权",
                            style = RuntimeTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "接入 Notion / GitHub / Gmail、网页登录态与手机技能",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BotCompactPill(text = "管理", primary = true, onClick = onOpenConnectors)
                }
            }
        }

        BotCookieIsolationCard(botId = bot.id, isPrivate = isPrivate, enabled = !busy)

        McpThreeTierMatrixCard(
            servers = mcpServers,
            allowedServers = capabilities,
            catalogServers = capabilityCatalog,
            enabled = !busy,
            onChange = { nextAllowed, nextCatalog ->
                capabilities = nextAllowed
                capabilityCatalog = nextCatalog
            },
        )

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(R.string.fbot_cap_advanced_toggle),
                        style = RuntimeTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    RuntimeTextButton(onClick = { showAdvanced = !showAdvanced }) {
                        RuntimeIcon(
                            if (showAdvanced) RuntimeIconName.ChevronUp else RuntimeIconName.ChevronDown,
                            Modifier.size(16.dp),
                        )
                    }
                }
                if (showAdvanced) {
                    BotToolCapabilitiesPanel(mcpServers, capabilities, capabilityTools, !busy) { capabilityTools = it }
                    BotCapabilityExpiryPanel(capabilityExpiry, !busy) { capabilityExpiry = it }
                }
            }
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            BotPrivacyAndWorkspaceSection(
                isPrivate = isPrivate,
                isMainBot = bot.isMainBot,
                workspacePath = workspacePath,
                approvalMode = approvalMode,
                enabled = !busy,
                onPrivateChange = { isPrivate = it },
                onWorkspaceChange = { workspacePath = it },
                onApprovalModeChange = { approvalMode = it },
            )
        }

        RuntimeButton(
            onClick = {
                onSaveSecurity(
                    capabilities,
                    capabilityTools,
                    capabilityExpiry,
                    capabilityCatalog,
                    isPrivate,
                    workspacePath,
                    approvalMode,
                )
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.fbot_save_security))
        }

        secretsPanel?.invoke()
        if (!isPrivate) {
            externalRuntime?.invoke()
        }
    }
}

@Composable
private fun McpThreeTierMatrixCard(
    servers: List<McpServerConfig>,
    allowedServers: List<String>?,
    catalogServers: List<String>,
    enabled: Boolean,
    onChange: (allowed: List<String>?, catalog: List<String>) -> Unit,
) {
    val enabledServers = remember(servers) { servers.filter { it.isEnabled } }
    RuntimeCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.fbot_cap_matrix_title), style = RuntimeTheme.typography.titleSmall)
            Text(
                stringResource(R.string.fbot_cap_matrix_desc),
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.fbot_cap_unrestricted_switch),
                    style = RuntimeTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                RuntimeSwitch(
                    checked = allowedServers == null && catalogServers.isEmpty(),
                    onCheckedChange = { allowAll ->
                        if (allowAll) onChange(null, emptyList())
                        else onChange(enabledServers.map { it.id }, emptyList())
                    },
                    enabled = enabled,
                )
            }
            enabledServers.forEach { server ->
                val tier = resolveServerTier(server.id, server.name, allowedServers, catalogServers)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        server.name,
                        style = RuntimeTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            BotCapabilityTier.ALWAYS to R.string.fbot_cap_tier_always,
                            BotCapabilityTier.CATALOG to R.string.fbot_cap_tier_catalog,
                            BotCapabilityTier.OFF to R.string.fbot_cap_tier_off,
                        ).forEach { (candidate, labelRes) ->
                            RuntimeFilterChip(
                                selected = tier == candidate,
                                onClick = {
                                    val (nextAllowed, nextCatalog) = applyServerTier(
                                        enabledServerIds = enabledServers.map { it.id },
                                        currentAllowed = allowedServers,
                                        currentCatalog = catalogServers,
                                        serverId = server.id,
                                        tier = candidate,
                                    )
                                    onChange(nextAllowed, nextCatalog)
                                },
                                enabled = enabled,
                                label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun resolveServerTier(
    serverId: String,
    serverName: String,
    allowedServers: List<String>?,
    catalogServers: List<String>,
): BotCapabilityTier {
    val keys = setOf(serverId.lowercase(), serverName.lowercase())
    val allowed = allowedServers == null || allowedServers.any { it.lowercase() in keys }
    if (!allowed) return BotCapabilityTier.OFF
    val inCatalog = catalogServers.any { it.lowercase() in keys }
    return if (inCatalog) BotCapabilityTier.CATALOG else BotCapabilityTier.ALWAYS
}

internal fun applyServerTier(
    enabledServerIds: List<String>,
    currentAllowed: List<String>?,
    currentCatalog: List<String>,
    serverId: String,
    tier: BotCapabilityTier,
): Pair<List<String>?, List<String>> {
    val lower = serverId.lowercase()
    val baseAllowed = (currentAllowed ?: enabledServerIds).filterNot { it.lowercase() == lower }
    val baseCatalog = currentCatalog.filterNot { it.lowercase() == lower }
    val nextAllowedList = when (tier) {
        BotCapabilityTier.ALWAYS, BotCapabilityTier.CATALOG -> baseAllowed + serverId
        BotCapabilityTier.OFF -> baseAllowed
    }
    val nextCatalog = if (tier == BotCapabilityTier.CATALOG) baseCatalog + serverId else baseCatalog
    val allEnabledSelected = enabledServerIds.isNotEmpty() &&
        enabledServerIds.all { id -> nextAllowedList.any { it.equals(id, ignoreCase = true) } }
    val normalizedAllowed = if (allEnabledSelected && nextCatalog.isEmpty()) null else nextAllowedList
    return normalizedAllowed to nextCatalog
}
