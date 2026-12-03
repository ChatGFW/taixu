package top.wkbin.taixu.ui.bot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.ChunkedText
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.core.model.bot.GroupToolStep
import top.wkbin.taixu.core.model.bot.MemoryScopeKind
import top.wkbin.taixu.core.model.bot.MemoryUpdateEvent
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.bot.BotOrchestrator
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator
import top.wkbin.taixu.harness.session.PromptSubmission
import top.wkbin.taixu.harness.session.SessionControl

@OptIn(ExperimentalCoroutinesApi::class)
class BotDirectChatViewModel(
    private val botRepository: PersonaBotRepository,
    private val orchestrator: BotOrchestrator,
    private val sessionControl: SessionControl,
    private val approvals: AgentApprovalRepository,
    private val scopedMemory: ScopedBotMemoryCoordinator? = null,
) : ViewModel() {
    private val boundBotId = MutableStateFlow<String?>(null)

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    private val _latestMemoryUpdate = MutableStateFlow<MemoryUpdateEvent?>(null)
    val latestMemoryUpdate: StateFlow<MemoryUpdateEvent?> = _latestMemoryUpdate.asStateFlow()
    fun dismissMemoryUpdate() { _latestMemoryUpdate.value = null }

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices = _notices.asSharedFlow()

    val bot: StateFlow<Bot?> = boundBotId.filterNotNull()
        .flatMapLatest { botRepository.observeBot(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val runState: StateFlow<SessionRunState> = combine(bot, sessionControl.sessionRunStates) { current, states ->
        current?.let { states[it.sessionId] } ?: SessionRunState.IDLE
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionRunState.IDLE)

    val pendingApprovals: StateFlow<List<AgentApprovalRequestEntity>> = bot
        .flatMapLatest { current ->
            if (current == null) flowOf(emptyList()) else approvals.pendingForSession(current.sessionId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val messages: StateFlow<List<GroupMessage>> = bot.flatMapLatest { current ->
        if (current == null) {
            flowOf(emptyList())
        } else {
            combine(
                sessionControl.messagesForSession(current.sessionId),
                sessionControl.sessionRunStates.map { it[current.sessionId] ?: SessionRunState.IDLE },
            ) { raw, state ->
                val active = state == SessionRunState.RUNNING || state == SessionRunState.WAITING_APPROVAL
                projectBotDirectMessages(current, raw, active)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            scopedMemory?.updates?.collect { event ->
                val current = bot.value ?: return@collect
                if ((event.scopeKind == MemoryScopeKind.BOT && event.targetId == current.id) ||
                    (event.scopeKind == MemoryScopeKind.TEAM && !current.isPrivate)
                ) {
                    _latestMemoryUpdate.value = event
                }
            }
        }
    }

    fun bind(botId: String) {
        if (boundBotId.value == botId) return
        boundBotId.value = botId
        viewModelScope.launch {
            val current = botRepository.getBot(botId) ?: return@launch
            runCatching {
                orchestrator.ensureSession(current)
                sessionControl.prepareRemoteSession(current.sessionId)
            }.onFailure { _notices.tryEmit("会话加载失败：${it.message}") }
        }
    }

    fun send(text: String) {
        val current = bot.value ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _sending.value) return
        viewModelScope.launch {
            _sending.value = true
            runCatching { orchestrator.sendMessageToBot(current.id, trimmed) }
                .onSuccess { res ->
                    if (res is PromptSubmission.Rejected) {
                        _notices.tryEmit("发送被拒绝：${res.reason}")
                    }
                }
                .onFailure { _notices.tryEmit("发送失败：${it.message}") }
            _sending.value = false
        }
    }

    fun stop() {
        val current = bot.value ?: return
        sessionControl.cancel(current.sessionId)
    }

    fun resolveApproval(id: String, approved: Boolean) {
        if (pendingApprovals.value.any { it.id == id }) {
            sessionControl.resolveApproval(id, approved)
        }
    }

    fun answerQuestion(id: String, answersJson: String) {
        if (pendingApprovals.value.any { it.id == id }) {
            sessionControl.resolveQuestion(id, answersJson)
        }
    }

    fun clearHistory() {
        val current = bot.value ?: return
        viewModelScope.launch {
            runCatching {
                sessionControl.cancel(current.sessionId)
                sessionControl.deleteSession(current.sessionId)
                orchestrator.ensureSession(current)
                sessionControl.prepareRemoteSession(current.sessionId)
            }.onFailure { _notices.tryEmit("清空失败：${it.message}") }
        }
    }
}

internal fun projectBotDirectMessages(
    bot: Bot,
    raw: List<HarnessMessage>,
    sessionActive: Boolean,
): List<GroupMessage> {
    if (raw.isEmpty()) return emptyList()
    val resultsByCallId = raw.filterIsInstance<ToolResult>().groupBy { it.toolCallId }
    val out = ArrayList<GroupMessage>()
    var index = 0
    while (index < raw.size) {
        val item = raw[index]
        if (item is UserMessage) {
            out += GroupMessage(
                id = item.id,
                groupId = bot.sessionId,
                senderId = "user_me",
                senderName = "我",
                senderType = GroupSenderType.USER,
                contentText = ChunkedText.of(item.text),
                timestamp = item.createdAt,
            )
            index++
            continue
        }
        val turnStart = index
        var nextUser = index
        while (nextUser < raw.size && raw[nextUser] !is UserMessage) nextUser++
        val slice = raw.subList(turnStart, nextUser)
        val isLastTurn = nextUser == raw.size
        val streaming = sessionActive && isLastTurn

        val assistants = slice.filterIsInstance<AssistantText>()
        val calls = slice.filterIsInstance<ToolCall>()
        if (assistants.isNotEmpty() || calls.isNotEmpty()) {
            val lastTextMsg = assistants.lastOrNull { it.textContent.hasText } ?: assistants.lastOrNull()
            val contentText = lastTextMsg?.textContent ?: ChunkedText.EMPTY
            val reasoning = buildList {
                calls.mapNotNullTo(this) { it.reasoning?.takeIf(String::isNotBlank) }
                assistants.mapNotNullTo(this) { it.reasoning?.takeIf(String::isNotBlank) }
            }.distinct().joinToString("\n\n").take(16_000)
            val steps = calls.map { call ->
                val settled = resultsByCallId[call.id]?.lastOrNull { !it.awaitingApproval }
                val name = call.rawToolName ?: call.tool.name
                GroupToolStep(
                    id = call.id,
                    name = name,
                    success = settled?.success,
                    durationMs = settled?.durationMs,
                    detail = summarizeToolStep(call.argPreview(), settled?.output),
                )
            }
            val firstAnchor = slice.first()
            out += GroupMessage(
                id = "turn:${firstAnchor.id}",
                groupId = bot.sessionId,
                senderId = bot.id,
                senderName = bot.name,
                senderType = GroupSenderType.BOT,
                contentText = contentText,
                timestamp = firstAnchor.createdAt,
                isStreaming = streaming,
                steps = steps,
                reasoning = reasoning,
            )
        }
        index = nextUser
    }
    return out
}

private fun summarizeToolStep(argSummary: String, output: String?): String? {
    val outPreview = output?.trim()?.takeIf { it.isNotEmpty() }?.take(400)
    return listOfNotNull(argSummary.takeIf { it.isNotEmpty() }, outPreview).joinToString("\n\n").ifBlank { null }
}
