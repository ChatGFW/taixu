package top.wkbin.taixu.ui.bot

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSegmentedControl
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeTopBar
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text

@Composable
fun BotsScreen(
    onBack: () -> Unit,
    onOpenBot: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onOpenBotChat: ((String) -> Unit)? = null,
    onOpenSession: ((String) -> Unit)? = null,
    onOpenGroupStudio: ((String) -> Unit)? = null,
    viewModel: BotListViewModel = koinViewModel(),
) {
    val bots by viewModel.bots.collectAsStateWithLifecycle()
    val modelProfiles by viewModel.modelProfiles.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val memberGroups by viewModel.memberGroups.collectAsStateWithLifecycle()
    val marketItems by viewModel.marketItems.collectAsStateWithLifecycle()
    val inboxState by viewModel.inboxState.collectAsStateWithLifecycle()
    val sessionStates by viewModel.sessionStates.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showInbox by rememberSaveable { mutableStateOf(false) }
    var showConnectors by rememberSaveable { mutableStateOf(false) }
    var takeoverUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreateBot by rememberSaveable { mutableStateOf(false) }
    var selectedTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
    var showTeamTemplates by rememberSaveable { mutableStateOf(false) }
    var showCreateGroup by rememberSaveable { mutableStateOf(false) }
    var showManageGroups by rememberSaveable { mutableStateOf(false) }
    var selectedMemberGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteGroup by remember { mutableStateOf<GroupChat?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importPackage)
    }

    LaunchedEffect(Unit) {
        viewModel.notices.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(tab) {
        if (tab == TAB_MARKET) viewModel.refreshMarket()
    }
    LaunchedEffect(memberGroups) {
        if (selectedMemberGroupId != null && memberGroups.none { it.id == selectedMemberGroupId }) {
            selectedMemberGroupId = null
        }
    }

    Scaffold(
        topBar = {
            RuntimeTopBar(
                title = stringResource(R.string.fbot_title),
                onBack = onBack,
                statusText = stringResource(R.string.fbot_subtitle),
                actions = {
                    RuntimeIconButton(
                        onClick = { showInbox = true },
                        contentDescription = stringResource(R.string.fbot_inbox_title),
                    ) {
                        Box {
                            RuntimeIcon(RuntimeIconName.Checklist, Modifier.size(20.dp))
                            if (inboxState.totalCount > 0) {
                                Surface(
                                    color = RuntimeTheme.colorScheme.error,
                                    shape = CircleShape,
                                    modifier = Modifier.align(Alignment.TopEnd),
                                ) {
                                    Text(
                                        text = if (inboxState.totalCount > 99) "99+" else "${inboxState.totalCount}",
                                        style = RuntimeTheme.typography.labelSmall,
                                        color = RuntimeTheme.colorScheme.onError,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 0.5.dp),
                                    )
                                }
                            }
                        }
                    }
                    RuntimeIconButton(
                        onClick = { showConnectors = true },
                        contentDescription = "应用连接器与网页授权",
                    ) {
                        RuntimeIcon(RuntimeIconName.Extension, Modifier.size(20.dp))
                    }
                    if (tab != TAB_MARKET) {
                        RuntimeIconButton(
                            onClick = { if (tab == TAB_BOTS) showCreateBot = true else showCreateGroup = true },
                            contentDescription = stringResource(
                                if (tab == TAB_BOTS) R.string.fbot_create_bot else R.string.fbot_create_group,
                            ),
                        ) {
                            RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp))
                        }
                    }
                    RuntimeIconMenu(
                        entries = listOf(
                            DropdownEntry(
                                items = listOf(
                                    DropdownItem(
                                        text = stringResource(R.string.fbot_import),
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.FolderDownload, mod.size(20.dp)) },
                                        onClick = {
                                            importLauncher.launch(
                                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                                            )
                                        },
                                    ),
                                    DropdownItem(
                                        text = stringResource(R.string.fbot_team_import),
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.Extension, mod.size(20.dp)) },
                                        onClick = {
                                            if (!uiState.busy) {
                                                selectedTemplateId = null
                                                showTeamTemplates = true
                                            }
                                        },
                                    ),
                                    DropdownItem(
                                        text = stringResource(R.string.fbot_manage_member_groups),
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.Tune, mod.size(20.dp)) },
                                        onClick = { showManageGroups = true },
                                    ),
                                ),
                            ),
                        ),
                    ) {
                        RuntimeIcon(RuntimeIconName.More, Modifier.size(22.dp))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val scrollPadding = runtimeScrollContentPadding(
            padding,
            runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
        )
        val screenHeader: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RuntimeSegmentedControl(
                    options = listOf(
                        stringResource(R.string.fbot_tab_bots),
                        stringResource(R.string.fbot_tab_groups),
                        stringResource(R.string.fbot_tab_market),
                    ),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                BotInboxBanner(
                    inboxState = inboxState,
                    onClick = { showInbox = true },
                )
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .then(runtimeScrollViewport(padding)),
        ) {
            when (tab) {
                TAB_BOTS -> BotList(
                    bots = bots,
                    groupCount = groups.size,
                    modelProfiles = modelProfiles,
                    memberGroups = memberGroups,
                    sessionStates = sessionStates,
                    inboxState = inboxState,
                    selectedGroupId = selectedMemberGroupId,
                    onSelectGroup = { selectedMemberGroupId = it },
                    onManageGroups = { showManageGroups = true },
                    onOpenBot = onOpenBot,
                    onChatBot = { bot ->
                        when {
                            onOpenBotChat != null -> onOpenBotChat(bot.id)
                            onOpenSession != null -> onOpenSession(bot.sessionId)
                            else -> onOpenBot(bot.id)
                        }
                    },
                    contentPadding = scrollPadding,
                    header = screenHeader,
                )
                TAB_GROUPS -> GroupList(
                    groups = groups,
                    adminName = { id -> bots.firstOrNull { it.id == id }?.name.orEmpty() },
                    onOpenGroup = onOpenGroup,
                    onOpenStudio = onOpenGroupStudio ?: onOpenGroup,
                    onImportTeam = { selectedTemplateId = null; showTeamTemplates = true },
                    onDeleteGroup = { pendingDeleteGroup = it },
                    contentPadding = scrollPadding,
                    header = screenHeader,
                )
                else -> MarketList(
                    items = marketItems,
                    installedNames = bots.map { it.name }.toSet(),
                    installingId = uiState.installingId,
                    onInstall = viewModel::installMarketBot,
                    onImportTeam = { selectedTemplateId = it; showTeamTemplates = true },
                    contentPadding = scrollPadding,
                    header = screenHeader,
                )
            }
        }
    }

    BotConnectorsOverlayHost(
        showHub = showConnectors,
        takeoverUrl = takeoverUrl,
        onDismissHub = { showConnectors = false },
        onOpenTakeoverUrl = { takeoverUrl = it },
        onDismissTakeover = { takeoverUrl = null },
        onOpenBotTemplates = { tab = TAB_MARKET },
    )
    if (showCreateBot) {
        CreateBotDialog(
            groups = groups,
            busy = uiState.busy,
            onDismiss = { showCreateBot = false },
            onCreate = { name, role, persona, groupId, avatarSeed ->
                viewModel.createBot(name, role, persona, groupId, avatarSeed)
                showCreateBot = false
            },
        )
    }
    if (showTeamTemplates) TeamTemplateDialog(onDismiss = { showTeamTemplates = false }, initialTemplateId = selectedTemplateId) { id, name ->
        val created = viewModel.importTeam(id, name)
        selectedMemberGroupId = created
        tab = TAB_BOTS
        showManageGroups = true
    }
    if (showInbox) {
        BotUnifiedInboxDialog(
            state = inboxState,
            onDismiss = { showInbox = false },
            onResolveApproval = viewModel::resolveInboxApproval,
            onAnswerQuestion = viewModel::answerInboxQuestion,
            onFulfillSecret = viewModel::fulfillSecretRequest,
            onDismissSecret = viewModel::dismissSecretRequest,
            onOpenBot = onOpenBot,
            onOpenGroup = onOpenGroup,
        )
    }
    if (showCreateGroup) {
        CreateGroupDialog(
            bots = bots.filter { !it.isPrivate },
            memberGroups = memberGroups,
            busy = uiState.busy,
            onDismiss = { showCreateGroup = false },
            onCreate = { name, description, adminBotId, memberIds, teamId ->
                viewModel.createGroup(name, description, adminBotId, memberIds, teamId)
                showCreateGroup = false
            },
        )
    }
    if (showManageGroups) {
        MemberGroupsDialog(
            groups = memberGroups,
            bots = bots,
            onDismiss = { showManageGroups = false },
            onSave = viewModel::saveTeamGroup,
            loadImpact = viewModel::teamImpact, loadVersions = viewModel::teamVersions,
            onPublish = viewModel::publishTeam, onUpgrade = viewModel::upgradeTeams,
            initialGroupId = selectedMemberGroupId,
            onDelete = viewModel::deleteMemberGroup,
        )
    }
    pendingDeleteGroup?.let { group ->
        RuntimeAlertDialog(
            onDismissRequest = { pendingDeleteGroup = null },
            title = { Text(stringResource(R.string.fbot_group_delete_title)) },
            text = { Text(stringResource(R.string.fbot_group_delete_confirm, group.name)) },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    viewModel.deleteGroup(group)
                    pendingDeleteGroup = null
                }) { Text(stringResource(R.string.fbot_delete)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { pendingDeleteGroup = null }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}

private const val TAB_BOTS = 0
private const val TAB_GROUPS = 1
private const val TAB_MARKET = 2
