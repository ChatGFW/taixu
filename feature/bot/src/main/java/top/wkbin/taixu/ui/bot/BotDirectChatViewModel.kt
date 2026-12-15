package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.Immutable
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
import top.wkbin.taixu.core.common.text.safeTake
import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.ChunkedText
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupAttachment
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
import top.wkbin.taixu.harness.groupchat.BotAttachmentPreparer
import top.wkbin.taixu.harness.session.PromptSubmission
import top.wkbin.taixu.harness.session.SessionControl

@Immutable
data class CreatedGroupJump(
    val groupId: String,
    val groupName: String,
)

@OptIn(ExperimentalCoroutinesApi::class)
class BotDirectChatViewModel(
    private val botRepository: PersonaBotRepository,
    private val orchestrator: BotOrchestrator,
    private val sessionControl: SessionControl,
    private val approvals: AgentApprovalRepository,
    private val scopedMemory: ScopedBotMemoryCoordinator? = null,
    private val attachmentPreparer: BotAttachmentPreparer? = null,
    private val sessionRepository: HarnessSessionRepository? = null,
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

    val createdGroupsByTurn: StateFlow<Map<String, List<CreatedGroupJump>>> = bot.flatMapLatest { current ->
        if (current == null) {
            flowOf(emptyMap())
        } else {
            sessionControl.messagesForSession(current.sessionId).map(::extractCreatedGroupsByTurn)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val directSessions: StateFlow<List<HarnessSessionEntity>> = bot.flatMapLatest { current ->
        val repo = sessionRepository
        if (current == null || repo == null) {
            flowOf(emptyList())
        } else {
            combine(
                botRepository.observeDirectSessionIds(current.id),
                repo.observeAll(),
            ) { ids, all ->
                val allowed = (ids + current.sessionId).toSet()
                all.filter { it.id in allowed }
                    .sortedWith(
                        compareByDescending<HarnessSessionEntity> { it.id == current.sessionId }
                            .thenByDescending { it.updatedAt },
                    )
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

    fun send(text: String, attachments: List<GroupAttachment> = emptyList()) {
        val current = bot.value ?: return
        val trimmed = text.trim()
        if ((trimmed.isEmpty() && attachments.isEmpty()) || _sending.value) return
        viewModelScope.launch {
            _sending.value = true
            runCatching {
                orchestrator.ensureSession(current)
                val prepared = if (attachments.isNotEmpty()) {
                    requireNotNull(attachmentPreparer) { "附件服务不可用" }.prepare(attachments)
                } else null
                val fullPrompt = buildString {
                    if (trimmed.isNotEmpty()) append(trimmed)
                    if (!prepared?.description.isNullOrBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        appendLine("【用户随消息上传的附件（已挂载至沙箱）】")
                        append(prepared.description)
                    }
                }
                if (prepared != null) {
                    attachmentPreparer?.bindToSession(current.sessionId, fullPrompt)
                }
                orchestrator.sendMessageToBot(current.id, fullPrompt, prepared?.imageUrls.orEmpty())
            }.onSuccess { res ->
                if (res is PromptSubmission.Rejected) {
                    _notices.tryEmit("发送被拒绝：${res.reason}")
                }
            }.onFailure { _notices.tryEmit("发送失败：${it.message}") }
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

    fun createNewDirectSession() {
        val current = bot.value ?: return
        viewModelScope.launch {
            runCatching {
                val newId = orchestrator.createDirectSession(current.id)
                sessionControl.prepareRemoteSession(newId)
            }.onFailure { _notices.tryEmit("新建对话失败：${it.message}") }
        }
    }

    fun switchDirectSession(sessionId: String) {
        val current = bot.value ?: return
        if (current.sessionId == sessionId) return
        viewModelScope.launch {
            runCatching {
                orchestrator.switchDirectSession(current.id, sessionId)
                sessionControl.prepareRemoteSession(sessionId)
            }.onFailure { _notices.tryEmit("切换对话失败：${it.message}") }
        }
    }

    fun deleteDirectSession(sessionId: String) {
        val current = bot.value ?: return
        viewModelScope.launch {
            runCatching {
                sessionControl.cancel(sessionId)
                val nextId = orchestrator.deleteDirectSession(current.id, sessionId)
                sessionControl.prepareRemoteSession(nextId)
            }.onFailure { _notices.tryEmit("删除对话失败：${it.message}") }
        }
    }

    fun renameDirectSession(sessionId: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                sessionRepository?.rename(sessionId, clean, System.currentTimeMillis())
            }.onFailure { _notices.tryEmit("重命名失败：${it.message}") }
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
                contentText = ChunkedText.of(botDisplayText(item.text)),
                timestamp = item.createdAt,
                attachments = item.imageUrls.mapIndexed { imageIndex, url ->
                    GroupAttachment(
                        name = "image-${imageIndex + 1}.jpg",
                        uri = url,
                        mimeType = "image/*",
                        sizeBytes = 0,
                    )
                } + botDocumentAttachmentNames(item.text).map { name ->
                    // 文档附件只保留展示用的名字：沙箱绝对路径无法回填成可打开的 content URI
                    GroupAttachment(name = name, uri = "", mimeType = "", sizeBytes = 0)
                },
            )
            index++
            continue
        }
        val turnStart = index
        var nextUser = index
        while (nextUser < raw.size && raw[nextUser] !is UserMessage) nextUser++
        val slice = raw.subList(turnStart, nextUser)
        val streaming = sessionActive && nextUser == raw.size

        val assistants = slice.filterIsInstance<AssistantText>()
        val calls = slice.filterIsInstance<ToolCall>()
        if (assistants.isNotEmpty() || calls.isNotEmpty()) {
            val lastTextMsg = assistants.lastOrNull { it.textContent.hasText } ?: assistants.lastOrNull()
            val contentText = lastTextMsg?.textContent ?: ChunkedText.EMPTY
            val reasoning = buildList {
                calls.mapNotNullTo(this) { it.reasoning?.takeIf(String::isNotBlank) }
                assistants.mapNotNullTo(this) { it.reasoning?.takeIf(String::isNotBlank) }
            }.distinct().joinToString("\n\n").safeTake(16_000)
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

internal fun extractCreatedGroupsByTurn(raw: List<HarnessMessage>): Map<String, List<CreatedGroupJump>> {
    if (raw.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, List<CreatedGroupJump>>()
    var index = 0
    while (index < raw.size) {
        if (raw[index] is UserMessage) {
            index++
            continue
        }
        val turnStart = index
        var nextUser = index
        while (nextUser < raw.size && raw[nextUser] !is UserMessage) nextUser++
        val slice = raw.subList(turnStart, nextUser)
        val firstAnchor = slice.firstOrNull()
        if (firstAnchor != null) {
            val jumps = slice.filterIsInstance<ToolResult>()
                .filter { it.success }
                .flatMap { res ->
                    CREATED_GROUP_REGEX.findAll(res.output).map { match ->
                        CreatedGroupJump(
                            groupName = match.groupValues[1],
                            groupId = match.groupValues[2],
                        )
                    }.toList()
                }
                .distinctBy { it.groupId }
            if (jumps.isNotEmpty()) {
                out["turn:${firstAnchor.id}"] = jumps
            }
        }
        index = nextUser
    }
    return out
}

private val CREATED_GROUP_REGEX = Regex("""已创建群聊「([^」]+)」[（(]group_id=([A-Za-z0-9._-]+)[）)]""")

private fun summarizeToolStep(argSummary: String, output: String?): String? {
    if (output != null && output.contains("```taixu-view")) {
        return output.trim().safeTake(4_500)
    }
    val outPreview = output?.trim()?.takeIf { it.isNotEmpty() }?.safeTake(400)
    return listOfNotNull(argSummary.takeIf { it.isNotEmpty() }, outPreview).joinToString("\n\n").ifBlank { null }
}
