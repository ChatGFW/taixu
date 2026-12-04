package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSegmentedControl
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeTopBar
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text

@Composable
fun BotDetailScreen(
    botId: String,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit = {},
    viewModel: BotDetailViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profiles by viewModel.modelProfiles.collectAsStateWithLifecycle()
    val mcpServers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val runtimeServerStatus by viewModel.externalRuntimeServerStatus.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var memoryPath by rememberSaveable(botId) { mutableStateOf<String?>(null) }
    var memoryHash by rememberSaveable(botId) { mutableStateOf<String?>(null) }
    var exportConfirm by rememberSaveable(botId) { mutableStateOf(false) }
    var includeHistory by rememberSaveable(botId) { mutableStateOf(true) }
    var showConnectors by rememberSaveable(botId) { mutableStateOf(false) }
    var takeoverUrl by rememberSaveable(botId) { mutableStateOf<String?>(null) }
    val bot = state.bot

    LaunchedEffect(botId) { viewModel.bind(botId) }
    LaunchedEffect(Unit) { viewModel.notices.collect { snackbarHostState.showSnackbar(it) } }
    LaunchedEffect(Unit) { viewModel.deleted.collect { onBack() } }

    Scaffold(
        topBar = {
            RuntimeTopBar(
                title = bot?.name ?: stringResource(R.string.fbot_loading),
                onBack = onBack,
                statusText = bot?.role,
                actions = {
                    RuntimeIconButton(
                        onClick = { bot?.let { onOpenSession(it.sessionId) } },
                        enabled = bot != null,
                        contentDescription = stringResource(R.string.fbot_open_session),
                    ) {
                        RuntimeIcon(RuntimeIconName.Chat, Modifier.size(20.dp))
                    }
                    if (bot != null) {
                        RuntimeIconMenu(
                            entries = listOf(
                                DropdownEntry(
                                    items = listOf(
                                        DropdownItem(
                                            text = stringResource(R.string.fbot_export),
                                            icon = { mod -> RuntimeIcon(RuntimeIconName.FolderDownload, mod.size(20.dp)) },
                                            onClick = { if (!state.busy) exportConfirm = true },
                                        ),
                                        DropdownItem(
                                            text = stringResource(R.string.fbot_delete),
                                            icon = { mod -> RuntimeIcon(RuntimeIconName.Trash, mod.size(20.dp)) },
                                            onClick = { if (!state.busy) confirmDelete = true },
                                        ),
                                    ),
                                ),
                            ),
                        ) {
                            RuntimeIcon(RuntimeIconName.More, Modifier.size(22.dp))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (bot == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (state.loading) {
                    RuntimeCircularProgressIndicator(Modifier.size(28.dp))
                } else {
                    Text(
                        stringResource(R.string.fbot_bot_missing),
                        color = RuntimeTheme.colorScheme.error,
                    )
                }
            }
            return@Scaffold
        }
        val scrollPadding = runtimeScrollContentPadding(
            padding,
            runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
        )
        val tabHeader: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuntimeSegmentedControl(
                    options = listOf(
                        stringResource(R.string.fbot_tab_persona),
                        stringResource(R.string.fbot_tab_security),
                        stringResource(R.string.fbot_tab_memory),
                        stringResource(R.string.fbot_tab_schedule),
                    ),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                MemoryUpdatedCapsule(
                    event = state.latestMemoryUpdate,
                    onDismiss = viewModel::dismissMemoryUpdate,
                    onClick = { tab = TAB_MEMORY; viewModel.dismissMemoryUpdate() },
                )
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .then(runtimeScrollViewport(padding)),
        ) {
            when (tab) {
                TAB_PERSONA -> BotPersonaPanel(
                    bot = bot,
                    busy = state.busy,
                    profiles = profiles,
                    onSaveIdentity = viewModel::saveIdentity,
                    contentPadding = scrollPadding,
                    header = tabHeader,
                )
                TAB_SECURITY -> BotSecurityAndCapabilitiesTab(
                    bot = bot,
                    busy = state.busy,
                    mcpServers = mcpServers,
                    onSaveSecurity = viewModel::saveSecurity,
                    onOpenConnectors = { showConnectors = true },
                    secretsPanel = {
                        BotSecretsPanel(
                            secrets = state.secrets,
                            enabled = !state.busy,
                            onSaveSecret = viewModel::saveSecret,
                            onDeleteSecret = viewModel::deleteSecret,
                        )
                    },
                    externalRuntime = {
                        BotExternalRuntimePanel(
                            bot = bot,
                            busy = state.busy,
                            tokens = state.runtimeTokens,
                            issuedPlaintext = state.issuedRuntimeToken,
                            serverStatus = runtimeServerStatus,
                            onIssue = viewModel::issueRuntimeToken,
                            onRevoke = viewModel::revokeRuntimeToken,
                            onRevokeExpired = viewModel::revokeExpiredRuntimeTokens,
                            onRestoreLocal = viewModel::restoreLocalRuntime,
                            onToggleServer = viewModel::toggleExternalRuntimeServer,
                            onClearIssued = viewModel::clearIssuedRuntimeToken,
                        )
                    },
                    contentPadding = scrollPadding,
                    header = tabHeader,
                )
                TAB_MEMORY -> BotMemoryPanel(
                    files = state.memoryFiles,
                    commits = state.commits,
                    busy = state.busy,
                    isPrivateBot = bot.isPrivate,
                    memoryScope = state.memoryScope,
                    memberGroups = state.memberGroups,
                    selectedGroupId = state.selectedMemoryGroupId,
                    onSelectScope = viewModel::selectMemoryScope,
                    onRollback = viewModel::rollback,
                    onOpenFile = { memoryPath = it },
                    onOpenDiff = { memoryHash = it },
                    contentPadding = scrollPadding,
                    header = tabHeader,
                )
                else -> BotSchedulePanel(
                    schedules = state.schedules,
                    deliveries = state.deliveries,
                    groups = state.groups,
                    busy = state.busy,
                    onAdd = viewModel::addSchedule,
                    onToggle = viewModel::setScheduleEnabled,
                    onDelete = viewModel::deleteSchedule,
                    contentPadding = scrollPadding,
                    header = tabHeader,
                )
            }
        }
    }

    val activeRepoId = viewModel.activeMemoryRepoId(botId)
    memoryPath?.let { path ->
        key(activeRepoId, path) {
            BotMemoryEditorDialog(
                path,
                { viewModel.closeMemoryDraft(activeRepoId, path); memoryPath = null },
                state = viewModel.memoryDraft(activeRepoId, path),
                load = { viewModel.readMemoryDocument(activeRepoId, path) },
                save = { document, content -> viewModel.saveMemoryDocument(activeRepoId, document, content) },
            )
        }
    }
    memoryHash?.let { hash ->
        key(activeRepoId, hash) {
            BotMemoryDiffDialog(hash, { memoryHash = null }) { viewModel.memoryDiff(activeRepoId, hash) }
        }
    }
    BotConnectorsOverlayHost(
        showHub = showConnectors,
        takeoverUrl = takeoverUrl,
        targetBotId = bot?.id,
        onDismissHub = { showConnectors = false },
        onOpenTakeoverUrl = { takeoverUrl = it },
        onDismissTakeover = { takeoverUrl = null },
    )
    if (exportConfirm && bot != null) {
        RuntimeAlertDialog(
            onDismissRequest = { exportConfirm = false },
            title = { Text(stringResource(R.string.fbot_export_history_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.fbot_export_history_note))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.fbot_export_history_include),
                            modifier = Modifier.weight(1f),
                        )
                        RuntimeSwitch(checked = includeHistory, onCheckedChange = { includeHistory = it })
                    }
                }
            },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    exportConfirm = false
                    viewModel.exportBot(includeHistory)
                }) { Text(stringResource(R.string.fbot_export)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { exportConfirm = false }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
    if (confirmDelete && bot != null) {
        RuntimeAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.fbot_delete_bot_title)) },
            text = { Text(stringResource(R.string.fbot_delete_bot_confirm, bot.name)) },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    confirmDelete = false
                    viewModel.deleteBot()
                }) { Text(stringResource(R.string.fbot_delete)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}

private const val TAB_PERSONA = 0
private const val TAB_SECURITY = 1
private const val TAB_MEMORY = 2
private const val TAB_SCHEDULE = 3
