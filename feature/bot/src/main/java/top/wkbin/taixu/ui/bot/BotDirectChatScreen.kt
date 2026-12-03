package top.wkbin.taixu.ui.bot

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeTopBar
import top.wkbin.taixu.ui.components.rememberProgrammaticScrollGuard
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text

@Composable
fun BotDirectChatScreen(
    botId: String,
    onBack: () -> Unit,
    onOpenSettings: (String) -> Unit,
    onOpenGroup: (String) -> Unit = {},
    onOpenWorkbench: ((String) -> Unit)? = null,
    viewModel: BotDirectChatViewModel = koinViewModel(),
) {
    val bot by viewModel.bot.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val createdGroupsByTurn by viewModel.createdGroupsByTurn.collectAsStateWithLifecycle()
    val runState by viewModel.runState.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val approvals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val memoryUpdate by viewModel.latestMemoryUpdate.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    rememberProgrammaticScrollGuard(listState)

    var following by remember { mutableStateOf(true) }
    var anchorId by remember { mutableStateOf<String?>(null) }
    var input by rememberSaveable(botId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var pendingAttachments by remember { mutableStateOf<List<GroupAttachment>>(emptyList()) }
    var showApproval by remember { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val remaining = MAX_ATTACHMENTS - pendingAttachments.size
        if (uris.size > remaining) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.fbot_attachment_limit, MAX_ATTACHMENTS))
            }
        }
        pendingAttachments = pendingAttachments + pickAttachments(context, uris.take(remaining))
    }

    val busy = runState == SessionRunState.RUNNING || runState == SessionRunState.WAITING_APPROVAL
    val chatEntries = remember(messages) { buildChatEntries(messages) }
    val yesterdayLabel = stringResource(R.string.fbot_yesterday)

    LaunchedEffect(botId) { viewModel.bind(botId) }
    LaunchedEffect(Unit) { viewModel.notices.collect { snackbarHostState.showSnackbar(it) } }

    GroupChatScrollEffects(
        listState = listState,
        messages = messages,
        following = following,
        onFollowingChange = { following = it },
        onAnchorChange = { anchorId = it },
    )

    val statusSubtitle = buildString {
        bot?.role?.takeIf { it.isNotBlank() }?.let { append(it) }
        if (busy) {
            if (isNotEmpty()) append(" · ")
            append(stringResource(R.string.fbot_state_running))
        } else if (bot?.isPrivate == true) {
            if (isNotEmpty()) append(" · ")
            append(stringResource(R.string.fbot_private_badge))
        }
    }

    Scaffold(
        topBar = {
            RuntimeTopBar(
                title = bot?.name ?: stringResource(R.string.fbot_loading),
                onBack = onBack,
                statusText = statusSubtitle.ifBlank { null },
                actions = {
                    RuntimeIconButton(
                        onClick = { bot?.let { onOpenSettings(it.id) } },
                        enabled = bot != null,
                        contentDescription = stringResource(R.string.fbot_bot_settings),
                    ) {
                        RuntimeIcon(RuntimeIconName.Settings, Modifier.size(20.dp))
                    }
                    RuntimeIconMenu(
                        entries = listOf(
                            DropdownEntry(
                                items = buildList {
                                    val sessionId = bot?.sessionId
                                    if (onOpenWorkbench != null && sessionId != null) {
                                        add(
                                            DropdownItem(
                                                text = stringResource(R.string.fbot_dm_open_workbench),
                                                icon = { mod -> RuntimeIcon(RuntimeIconName.Terminal, mod.size(20.dp)) },
                                                onClick = { onOpenWorkbench(sessionId) },
                                            ),
                                        )
                                    }
                                    add(
                                        DropdownItem(
                                            text = stringResource(R.string.fbot_clear_messages),
                                            icon = { mod -> RuntimeIcon(RuntimeIconName.Trash, mod.size(20.dp)) },
                                            onClick = { confirmClear = true },
                                        ),
                                    )
                                },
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
        Column(
            Modifier
                .fillMaxSize()
                .then(runtimeScrollViewport(padding))
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (messages.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(
                                runtimeContentPadding(
                                    horizontal = 20.dp,
                                    top = 24.dp + padding.calculateTopPadding(),
                                    bottom = 16.dp,
                                ),
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        bot?.let { current ->
                            BotAvatar(current, 68.dp, active = busy)
                            Spacer(Modifier.height(10.dp))
                            Text(current.name, style = RuntimeTheme.typography.titleLarge)
                            Text(
                                current.role,
                                style = RuntimeTheme.typography.bodySmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(16.dp))
                            val starters = if (current.isMainBot) {
                                listOf(
                                    stringResource(R.string.fbot_dm_empty_chief_1),
                                    stringResource(R.string.fbot_dm_empty_chief_2),
                                )
                            } else {
                                listOf(stringResource(R.string.fbot_dm_empty_member_1))
                            }
                            starters.forEach { starter ->
                                RuntimeCard(
                                    onClick = {
                                        following = true
                                        anchorId = null
                                        viewModel.send(starter)
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                ) {
                                    Text(starter, style = RuntimeTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        overscrollEffect = null,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = runtimeContentPadding(
                            horizontal = 16.dp,
                            top = 8.dp + padding.calculateTopPadding(),
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.Top,
                    ) {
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
                                    bot = bot,
                                    firstInGroup = entry.firstInGroup,
                                    lastInGroup = entry.lastInGroup,
                                    onOpenBot = onOpenSettings,
                                )
                                createdGroupsByTurn[entry.message.id]?.forEach { jump ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                        horizontalArrangement = Arrangement.Start,
                                    ) {
                                        RuntimeFilledTonalButton(onClick = { onOpenGroup(jump.groupId) }) {
                                            RuntimeIcon(RuntimeIconName.Chat, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.fbot_dm_enter_created_group, jump.groupName))
                                            Spacer(Modifier.width(4.dp))
                                            RuntimeIcon(RuntimeIconName.ChevronRight, Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MemoryUpdatedCapsule(
                event = memoryUpdate,
                onDismiss = viewModel::dismissMemoryUpdate,
                onClick = {
                    viewModel.dismissMemoryUpdate()
                    bot?.let { onOpenSettings(it.id) }
                },
            )
            approvals.firstOrNull()?.let { req ->
                RuntimeTextButton(onClick = { showApproval = true }) {
                    Text(stringResource(R.string.fbot_pending_action, approvals.size))
                }
                if (showApproval) {
                    GroupApprovalDialog(
                        request = req,
                        onDismiss = { showApproval = false },
                        onDecide = { allowed -> viewModel.resolveApproval(req.id, allowed); showApproval = false },
                        onAnswer = { ans -> viewModel.answerQuestion(req.id, ans); showApproval = false },
                    )
                }
            }

            GroupChatComposer(
                members = emptyList(),
                value = input,
                attachments = pendingAttachments,
                sending = sending,
                busy = busy,
                stopping = false,
                onValueChange = { input = it },
                onMention = {},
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
        }
    }

    if (confirmClear) {
        RuntimeAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.fbot_clear_title)) },
            text = { Text(stringResource(R.string.fbot_clear_confirm)) },
            confirmButton = {
                RuntimeTextButton(onClick = {
                    confirmClear = false
                    viewModel.clearHistory()
                }) { Text(stringResource(R.string.fbot_clear_messages)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}
