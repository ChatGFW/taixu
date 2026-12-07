package top.wkbin.taixu.ui.bot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import top.wkbin.taixu.ui.miuix.EmptyScaffoldTopBar
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.wkbin.taixu.ui.miuix.ScaffoldDefaults
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.model.bot.Bot
import androidx.compose.ui.text.input.TextFieldValue
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.rememberProgrammaticScrollGuard
import top.wkbin.taixu.ui.components.runtimeContentPadding
enum class GroupChatViewMode {
    CHAT,
    STUDIO,
}
@Composable
fun GroupChatScreen(
    groupId: String,
    onBack: () -> Unit,
    onOpenBot: (String) -> Unit = {},
    initialMode: GroupChatViewMode = GroupChatViewMode.CHAT,
    viewModel: GroupChatViewModel = koinViewModel(),
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val members by viewModel.members.collectAsStateWithLifecycle()
    val team by viewModel.team.collectAsStateWithLifecycle()
    val teamGroups by viewModel.teamGroups.collectAsStateWithLifecycle()
    val governance by viewModel.governance.collectAsStateWithLifecycle()
    val proposals by viewModel.proposals.collectAsStateWithLifecycle()
    val taskBudgets by viewModel.taskBudgets.collectAsStateWithLifecycle()
    val allBots by viewModel.allBots.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val activeAssignments by viewModel.activeAssignments.collectAsStateWithLifecycle()
    val workAssignments by viewModel.groupAssignments.collectAsStateWithLifecycle()
    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val pendingSecretBotIds by viewModel.pendingSecretBotIds.collectAsStateWithLifecycle()
    val todos by viewModel.todos.collectAsStateWithLifecycle()
    val groupMemory by viewModel.groupMemoryText.collectAsStateWithLifecycle()
    val teamMemory by viewModel.teamMemoryText.collectAsStateWithLifecycle()
    val exportFile by viewModel.exportFile.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    rememberProgrammaticScrollGuard(listState)
    val scope = rememberCoroutineScope()
    var following by remember { mutableStateOf(true) }
    var anchorId by remember { mutableStateOf<String?>(null) }
    val unseen = if (following) 0 else countUnseen(messages, anchorId)
    var input by rememberSaveable(groupId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var pendingAttachments by remember { mutableStateOf<List<GroupAttachment>>(emptyList()) }
    var showMembers by rememberSaveable { mutableStateOf(false) }
    var showGovernance by rememberSaveable { mutableStateOf(false) }
    var showTeamTemplates by rememberSaveable { mutableStateOf(false) }
    var showTeam by rememberSaveable { mutableStateOf(false) }
    var showBudget by rememberSaveable { mutableStateOf(false) }
    var viewMode by rememberSaveable(groupId) { mutableStateOf(initialMode) }
    BackHandler(enabled = viewMode == GroupChatViewMode.STUDIO) {
        viewMode = GroupChatViewMode.CHAT
    }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var boardTab by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var showConnectors by rememberSaveable { mutableStateOf(false) }
    var takeoverUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val (takeoverState, takeoverBus) = rememberBrowserTakeoverState()
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val remaining = MAX_ATTACHMENTS - pendingAttachments.size
        if (uris.size > remaining) {
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(R.string.fbot_attachment_limit, MAX_ATTACHMENTS),
                )
            }
        }
        pendingAttachments = pendingAttachments + pickAttachments(context, uris.take(remaining))
    }
    val memberById = remember(members) { members.associateBy(Bot::id) }
    val chatEntries = remember(messages) { buildChatEntries(messages) }
    val workSummary = remember(workAssignments, activeAssignments, messages) { summarizeGroupWork(workAssignments, activeAssignments, messages) }
    val busy = workSummary.active > 0
    val yesterdayLabel = stringResource(R.string.fbot_yesterday)
    val admin = remember(members, state.group?.adminBotId) {
        members.firstOrNull { it.id == state.group?.adminBotId }
    }
    val statusText = if (admin != null) {
        stringResource(R.string.fbot_group_meta, members.size, admin.name)
    } else {
        stringResource(R.string.fbot_group_members, members.size)
    }
    LaunchedEffect(groupId) { viewModel.bind(groupId) }
    LaunchedEffect(Unit) { viewModel.notices.collect { snackbarHostState.showSnackbar(it) } }
    LaunchedEffect(exportFile) {
        exportFile?.let { file ->
            runCatching { shareDiagnostics(context, file) }
                .onFailure {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.fbot_share_failed, it.message.orEmpty()),
                    )
                }
            viewModel.consumeExportFile()
        }
    }
    GroupChatScrollEffects(
        listState = listState,
        messages = messages,
        following = following,
        onFollowingChange = { following = it },
        onAnchorChange = { anchorId = it },
    )
    val studio = viewMode == GroupChatViewMode.STUDIO
    Scaffold(
        contentWindowInsets = if (studio) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
        // STUDIO 必须用 EmptyScaffoldTopBar 同一引用，否则会误开零尺寸 textureBlur。
        topBar = if (studio) EmptyScaffoldTopBar else {
            {
                GroupChatTopBar(
                    viewMode = viewMode, groupName = state.group?.name.orEmpty(),
                    statusText = statusText, busy = busy, workSummary = workSummary,
                    exporting = state.exporting, onBack = onBack, onSwitchMode = { viewMode = it },
                    onExportDiagnostics = viewModel::exportDiagnostics, onShowInfo = { showInfo = true },
                    openTodoCount = todos.count { !it.done },
                    onShowBoard = { viewModel.refreshBoardMemory(); boardTab = 0 },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = if (studio) Color(0xFFEAF2FC) else RuntimeTheme.colorScheme.surface,
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .then(
                    if (studio) Modifier
                    else Modifier
                        .then(runtimeScrollViewport(padding))
                        .padding(bottom = padding.calculateBottomPadding())
                        .background(groupBackgroundBrush(state.group?.background)),
                ),
        ) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (studio) {
                    CyberWebStudio(
                        members = members,
                        messages = messages,
                        assignments = workAssignments,
                        onSelectBot = { bot -> input = insertGroupMention(input, bot.name) },
                        onOpenBot = onOpenBot,
                        onCancelAssignment = viewModel::cancelAssignment,
                        onContinueAssignment = viewModel::continueAssignment,
                        onBackToChat = { viewMode = GroupChatViewMode.CHAT },
                        onDispatchTask = { targetBotId, prompt ->
                            val target = targetBotId?.let { id -> members.firstOrNull { it.id == id } }
                            val msg = if (target != null) "@${target.name} $prompt" else prompt
                            following = true
                            anchorId = null
                            viewModel.send(msg, emptyList())
                        },
                        onAddTodo = viewModel::addTodo,
                        onToggleTodo = viewModel::toggleTodo,
                        waitingSessions = pendingApprovals.map { OfficeWait(it.sessionId, it.createdAt, it.expiresAt) },
                        todos = todos,
                        secretWaitingBotIds = pendingSecretBotIds,
                        browserTakeoverActive = takeoverState.helpRequested || takeoverState.humanInControl,
                        onOpenConnectors = { showConnectors = true },
                        onOpenBrowserTakeover = { takeoverUrl = takeoverState.activeUrl },
                        modifier = Modifier.fillMaxSize(),
                        footer = {
                            GroupPendingActions(viewModel)
                            PixelOfficeComposer(
                                members = members,
                                value = input,
                                attachments = pendingAttachments,
                                sending = state.sending,
                                busy = busy,
                                stopping = state.stopping,
                                onValueChange = { input = it },
                                onMention = { name -> input = insertGroupMention(input, name) },
                                onAttach = { attachmentPicker.launch(arrayOf("*/*")) },
                                onRemoveAttachment = { pendingAttachments = pendingAttachments - it },
                                onSend = {
                                    following = true
                                    anchorId = null
                                    viewModel.send(input.text, pendingAttachments)
                                    input = TextFieldValue()
                                    pendingAttachments = emptyList()
                                },
                                onStop = viewModel::stop,
                            )
                        },
                    )
                } else if (messages.isEmpty()) {
                Box(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(runtimeContentPadding(horizontal = 20.dp, top = padding.calculateTopPadding(), bottom = 12.dp)),
                    contentAlignment = Alignment.Center,
                ) { EmptyPanel(RuntimeIconName.Bot, stringResource(R.string.fbot_chat_empty_title), stringResource(R.string.fbot_chat_empty_hint)) }
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        // 避开 EdgeEffect 拖拽分派的 pending scroll 框架校验闪退。
                        overscrollEffect = null,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = runtimeContentPadding(
                            horizontal = 16.dp,
                            top = 8.dp + padding.calculateTopPadding(),
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.Top,
                    ) {
                        if (members.size > 1) {
                            item(key = "coworking-desk-bar") {
                                GroupCoworkingDeskBar(
                                    members = members,
                                    messages = messages,
                                    assignments = workAssignments,
                                    onSelectBot = { bot -> input = insertGroupMention(input, bot.name) },
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                    initialExpanded = false,
                                )
                            }
                        }
                        items(chatEntries, key = { it.message.id }) { entry ->
                            Column(
                                modifier = Modifier.padding(
                                    top = when {
                                        entry.showSeparator -> 0.dp
                                        entry.firstInGroup -> 10.dp
                                        else -> 2.dp
                                    },
                                ),
                            ) {
                                if (entry.showSeparator) {
                                    TimeSeparator(separatorLabel(entry.message.timestamp, yesterdayLabel))
                                }
                                GroupMessageRow(
                                    message = entry.message,
                                    bot = memberById[entry.message.senderId],
                                    firstInGroup = entry.firstInGroup,
                                    lastInGroup = entry.lastInGroup,
                                    onOpenBot = onOpenBot,
                                    onQuickReply = { following = true; anchorId = null; viewModel.send(it, emptyList()) },
                                )
                            }
                        }
                    }
                    ChatJumpLatestFab(
                        visible = !following && listState.canScrollForward,
                        unseen = unseen,
                        onClick = {
                            following = true
                            anchorId = null
                            scope.launch { listState.animateToBottom() }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
                    )
                }
            }
            }
            if (!studio) {
            BrowserTakeoverBanner(
                state = takeoverState,
                onOpenTakeover = { takeoverUrl = takeoverState.activeUrl },
                onReleaseQuick = { takeoverBus.releaseControlToBot() },
            )
            GroupPendingActions(viewModel, onOpenMemoryBoard = { viewModel.refreshBoardMemory(); boardTab = 1 })
            GroupChatComposer(
                members = members, value = input, attachments = pendingAttachments,
                sending = state.sending, busy = busy, stopping = state.stopping,
                onValueChange = { input = it },
                onMention = { name -> input = insertGroupMention(input, name) },
                onAttach = { attachmentPicker.launch(arrayOf("*/*")) },
                onRemoveAttachment = { attachment -> pendingAttachments = pendingAttachments - attachment },
                onSend = {
                    following = true; anchorId = null
                    viewModel.send(input.text, pendingAttachments)
                    input = TextFieldValue(); pendingAttachments = emptyList()
                },
                onStop = viewModel::stop,
                onOpenConnectors = { showConnectors = true },
            )
            }
        }
    }
    BotConnectorsOverlayHost(
        showHub = showConnectors,
        takeoverUrl = takeoverUrl,
        targetBotId = admin?.id,
        onDismissHub = { showConnectors = false },
        onOpenTakeoverUrl = { takeoverUrl = it },
        onDismissTakeover = { takeoverUrl = null },
        onHandbackResume = if (takeoverState.helpRequested || busy) {
            { url -> viewModel.send("我已在内置浏览器完成人工操作（$url），请继续推进任务。", emptyList()) }
        } else null,
    )
    boardTab?.let { initialTab ->
        GroupBoardSheet(
            todos = todos, members = members, groupMemory = groupMemory, teamMemory = teamMemory,
            initialTab = initialTab, onDismiss = { boardTab = null },
            onAddTodo = viewModel::addTodo, onToggleTodo = viewModel::toggleTodo,
            onRemoveTodo = viewModel::removeTodo, onClearCompleted = viewModel::clearCompletedTodos,
        )
    }
    if (showInfo) {
        state.group?.let { group ->
            GroupInfoDialog(
                group = group, members = members, deleting = state.deleting,
                onDismiss = { showInfo = false },
                onSave = { name, description, background, replyMode, unifiedApprovalMode ->
                    viewModel.updateGroup(name, description, background, replyMode, unifiedApprovalMode); showInfo = false
                },
                onTransferAdmin = { viewModel.transferAdmin(it) },
                onDelete = { showInfo = false; viewModel.deleteGroup(onBack) },
                onManageMembers = { showInfo = false; showMembers = true },
                onManageGovernance = { showInfo = false; showGovernance = true },
                onImportTeam = { showInfo = false; showTeamTemplates = true },
                onManageTeam = { showInfo = false; showTeam = true },
                onManageBudget = { showInfo = false; showBudget = true },
                onClearMessages = { showInfo = false; confirmClear = true },
            )
        }
    }
    if (showTeamTemplates) TeamReferenceDialog(teamGroups, allBots, state.group?.teamGroupId, { showTeamTemplates = false }, viewModel::referenceTeam)
    if (showGovernance) ProposalRecordsDialog(proposals, { showGovernance = false })
    if (showTeam) team?.let { TeamGraphDialog(it, governance, members, { showTeam = false }, workAssignments, proposals, state.group, messages) }
    if (showBudget) GroupBudgetDialog(state.group?.taskBudgetTokens ?: 0, taskBudgets, { showBudget = false }, viewModel::saveBudget)
    if (showMembers) {
        GroupMembersDialog(
            allBots = allBots, initialMembers = members, adminBotId = state.group?.adminBotId.orEmpty(),
            onDismiss = { showMembers = false }, onConfirm = { viewModel.saveMembers(it); showMembers = false },
        )
    }
    if (confirmClear) {
        RuntimeAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.fbot_clear_title)) },
            text = { Text(stringResource(R.string.fbot_clear_confirm)) },
            confirmButton = { RuntimeTextButton(onClick = { confirmClear = false; viewModel.clearMessages() }) { Text(stringResource(R.string.fbot_clear_messages)) } },
            dismissButton = { RuntimeTextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.fbot_cancel)) } },
        )
    }
}
