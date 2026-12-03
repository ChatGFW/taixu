package top.wkbin.taixu.ui.bot

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.database.repository.BotGroupSessionRepository
import top.wkbin.taixu.core.database.repository.BotMemberGroupRepository
import top.wkbin.taixu.core.database.repository.BotScheduleRepository
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.GroupTodoRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.database.repository.TaskBudgetRepository
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotMemberGroup
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.core.model.bot.GroupGovernance
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupReplyMode
import top.wkbin.taixu.core.model.bot.GroupTodoItem
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.harness.bot.ActiveBotAssignment
import top.wkbin.taixu.harness.bot.BotAssignmentRuntime
import top.wkbin.taixu.harness.bot.BotAssignmentTracker
import top.wkbin.taixu.harness.bot.BotOrchestrator
import top.wkbin.taixu.harness.bot.diagnostics.BotDiagnosticsExporter
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.groupchat.GroupChatDispatcher
import top.wkbin.taixu.core.model.bot.MemoryScopeKind
import top.wkbin.taixu.core.model.bot.MemoryUpdateEvent
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator
import top.wkbin.taixu.harness.session.SessionControl

data class GroupChatUiState(
    val group: GroupChat? = null,
    val sending: Boolean = false,
    val exporting: Boolean = false,
    val stopping: Boolean = false,
    val deleting: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class GroupChatViewModel(
    private val context: Context,
    private val groupRepository: GroupChatRepository,
    private val botRepository: PersonaBotRepository,
    private val dispatcher: GroupChatDispatcher,
    private val exporter: BotDiagnosticsExporter,
    private val assignments: BotAssignmentTracker,
    private val assignmentRuntime: BotAssignmentRuntime,
    private val orchestrator: BotOrchestrator,
    private val scheduleRepository: BotScheduleRepository,
    private val groupSessions: BotGroupSessionRepository,
    private val approvals: AgentApprovalRepository,
    private val sessionControl: SessionControl,
    private val budgets: TaskBudgetRepository? = null,
    private val memberGroups: BotMemberGroupRepository? = null,
    private val scopedMemory: ScopedBotMemoryCoordinator? = null,
    private val todoRepository: GroupTodoRepository? = null,
    private val memoryManager: BotMemoryManager? = null,
    secretRepository: BotSecretRepository? = null,
) : ViewModel() {
    val pendingSecretBotIds: StateFlow<Set<String>> = (secretRepository?.observePendingRequests() ?: flowOf(emptyList()))
        .map { list -> list.mapNotNull { it.requestedByBotId ?: it.scopeBotId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private val _uiState = MutableStateFlow(GroupChatUiState())
    val uiState: StateFlow<GroupChatUiState> = _uiState.asStateFlow()

    private val _latestMemoryUpdate = MutableStateFlow<MemoryUpdateEvent?>(null)
    val latestMemoryUpdate: StateFlow<MemoryUpdateEvent?> = _latestMemoryUpdate.asStateFlow()
    fun dismissMemoryUpdate() { _latestMemoryUpdate.value = null }

    private val _groupMemoryText = MutableStateFlow("")
    val groupMemoryText: StateFlow<String> = _groupMemoryText.asStateFlow()
    private val _teamMemoryText = MutableStateFlow("")
    val teamMemoryText: StateFlow<String> = _teamMemoryText.asStateFlow()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices = _notices.asSharedFlow()

    private val _exportFile = MutableStateFlow<File?>(null)
    val exportFile = _exportFile.asStateFlow()

    private val groupId = MutableStateFlow<String?>(null)
    val teamGroups = memberGroups?.observeGroups()?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
        ?: MutableStateFlow(emptyList<BotMemberGroup>())
    suspend fun referenceTeam(id: String) { groupRepository.attachTeam(requireNotNull(groupId.value), id) }
    init {
        viewModelScope.launch {
            groupId.filterNotNull().flatMapLatest { id -> groupRepository.observeGroups().map { rows -> rows.firstOrNull { it.id == id } } }
                .collect { group -> _uiState.update { it.copy(group = group) } }
        }
        viewModelScope.launch {
            scopedMemory?.updates?.collect { event ->
                val currentGroup = groupId.value
                if ((event.scopeKind == MemoryScopeKind.GROUP && event.targetId == currentGroup) || event.scopeKind == MemoryScopeKind.TEAM) {
                    _latestMemoryUpdate.value = event
                    currentGroup?.let { refreshSharedMemory(it) }
                }
            }
        }
    }
    val taskBudgets = groupId.filterNotNull().flatMapLatest { budgets?.observe(it) ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    suspend fun saveBudget(id: String?, tokens: Long) {
        val repo = requireNotNull(budgets) { "预算设置不可用" }
        val group = requireNotNull(groupId.value)
        if (id == null) {
            repo.setDefault(group, tokens)
            _uiState.update { it.copy(group = it.group?.copy(taskBudgetTokens = tokens)) }
        } else repo.setLimit(group, id, tokens)
    }
    val team = groupId.filterNotNull().flatMapLatest { groupRepository.observeTeam(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val governance = groupId.filterNotNull().flatMapLatest { groupRepository.observeGovernance(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupGovernance())
    val proposals = groupId.filterNotNull().flatMapLatest { groupRepository.observeProposals(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val messages: StateFlow<List<GroupMessage>> = groupId.filterNotNull()
        .flatMapLatest { dispatcher.observeMessages(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val members: StateFlow<List<Bot>> = groupId.filterNotNull()
        .flatMapLatest { dispatcher.observeMembers(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingApprovals: StateFlow<List<AgentApprovalRequestEntity>> = groupId.filterNotNull()
        .flatMapLatest { id ->
            combine(sessionControl.sessionRunStates, assignments.observeForGroup(id)) { _, tasks -> tasks }.flatMapLatest { tasks ->
                val ids = (groupSessions.listSessionIdsForGroup(id) + tasks.filter { it.independent }.mapNotNull { it.sessionId }).distinct()
                if (ids.isEmpty()) flowOf(emptyList())
                else combine(ids.map(approvals::pendingForSession)) { rows -> rows.flatMap { it }.sortedBy { it.createdAt } }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun resolveApproval(id: String, approved: Boolean) {
        if (pendingApprovals.value.any { it.id == id }) sessionControl.resolveApproval(id, approved)
    }

    fun answerQuestion(id: String, answers: String) {
        if (pendingApprovals.value.any { it.id == id }) sessionControl.resolveQuestion(id, answers)
    }

    val allBots: StateFlow<List<Bot>> = botRepository.observeBots()
        .map { list -> list.filter { !it.isPrivate } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeAssignments: StateFlow<List<ActiveBotAssignment>> = groupId.filterNotNull()
        .flatMapLatest { id -> assignments.active.map { list -> list.filter { it.groupId == id } } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val groupAssignments: StateFlow<List<BotAssignment>> = groupId.filterNotNull()
        .flatMapLatest { assignments.observeForGroup(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val todos: StateFlow<List<GroupTodoItem>> = groupId.filterNotNull()
        .flatMapLatest { todoRepository?.observeForGroup(it) ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addTodo(title: String) {
        val gid = groupId.value ?: return
        val repo = todoRepository ?: return
        viewModelScope.launch { runCatching { repo.addTodo(gid, title) }.onFailure { _notices.tryEmit("添加待办失败：${it.message}") } }
    }

    fun toggleTodo(todoId: String, done: Boolean) {
        val gid = groupId.value ?: return
        val repo = todoRepository ?: return
        viewModelScope.launch { repo.setDone(gid, todoId, done) }
    }

    fun removeTodo(todoId: String) {
        val gid = groupId.value ?: return
        val repo = todoRepository ?: return
        viewModelScope.launch { repo.removeTodo(gid, todoId) }
    }

    fun clearCompletedTodos() {
        val gid = groupId.value ?: return
        val repo = todoRepository ?: return
        viewModelScope.launch { repo.clearCompleted(gid) }
    }

    fun refreshBoardMemory() {
        groupId.value?.let { gid -> viewModelScope.launch { refreshSharedMemory(gid) } }
    }

    private suspend fun refreshSharedMemory(gid: String) {
        val mem = memoryManager ?: return
        _groupMemoryText.value = runCatching { mem.readMemory("group-$gid", ScopedBotMemoryCoordinator.GROUP_MAIN_FILE) }.getOrDefault("")
        _teamMemoryText.value = runCatching { mem.readMemory(ScopedBotMemoryCoordinator.TEAM_REPO_ID, ScopedBotMemoryCoordinator.TEAM_MAIN_FILE) }.getOrDefault("")
    }

    fun bind(groupId: String) {
        if (this.groupId.value == groupId) return
        this.groupId.value = groupId
        viewModelScope.launch {
            _uiState.update { it.copy(group = groupRepository.getGroup(groupId)) }
            refreshSharedMemory(groupId)
        }
    }

    fun send(text: String, attachments: List<GroupAttachment> = emptyList()) {
        val groupId = groupId.value ?: return
        if ((text.isBlank() && attachments.isEmpty()) || _uiState.value.sending) return
        viewModelScope.launch {
            _uiState.update { it.copy(sending = true) }
            runCatching { dispatcher.onUserSend(groupId, text, attachments) }
                .onFailure { _notices.tryEmit("发送失败：${it.message}") }
            _uiState.update { it.copy(sending = false) }
        }
    }

    fun updateGroup(
        name: String,
        description: String,
        background: String,
        replyMode: GroupReplyMode,
        unifiedApprovalMode: String? = currentUnifiedApprovalMode(),
    ) {
        val groupId = groupId.value ?: return
        val current = _uiState.value.group ?: return
        viewModelScope.launch {
            runCatching {
                val updated = current.copy(
                    name = name.trim().take(40).ifBlank { current.name },
                    description = description.trim().take(200),
                    background = background,
                    replyMode = replyMode,
                    unifiedApprovalMode = unifiedApprovalMode,
                )
                groupRepository.saveGroup(updated)
                updated
            }.onSuccess {
                _uiState.update { state -> state.copy(group = it) }
                _notices.tryEmit(context.getString(R.string.fbot_group_updated))
            }.onFailure {
                _notices.tryEmit(context.getString(R.string.fbot_error, it.message.orEmpty()))
            }
        }
    }

    private fun currentUnifiedApprovalMode(): String? =
        _uiState.value.group?.unifiedApprovalMode

    /** 群管理员移交（仅用户操作；新管理员须为本群成员，团队组不可单独移交）。 */
    fun transferAdmin(newAdminBotId: String) {
        val groupId = groupId.value ?: return
        viewModelScope.launch {
            runCatching { groupRepository.transferAdmin(groupId, newAdminBotId) }
                .onSuccess { _uiState.update { state -> state.copy(group = groupRepository.getGroup(groupId)) } }
                .onFailure { _notices.tryEmit("移交失败：${it.message}") }
        }
    }

    /** 解散群聊：停止运行、删除群维度会话与定时任务，再删除群记录。 */
    fun deleteGroup(onDeleted: () -> Unit) {
        val groupId = groupId.value ?: return
        if (_uiState.value.deleting) return
        viewModelScope.launch {
            _uiState.update { it.copy(deleting = true) }
            runCatching {
                assignmentRuntime.cancelGroup(groupId)
                dispatcher.cancelGroup(groupId)
                assignments.cancelGroup(groupId)
                orchestrator.deleteGroupSessions(groupId)
                // 按群一次删掉全部定时任务：原实现逐 bot 观察全表再逐条删，是 N+1。
                scheduleRepository.deleteForGroup(groupId)
                groupRepository.deleteGroup(groupId)
            }.onSuccess {
                onDeleted()
            }.onFailure {
                _uiState.update { state -> state.copy(deleting = false) }
                _notices.tryEmit(context.getString(R.string.fbot_error, it.message.orEmpty()))
            }
        }
    }

    fun clearMessages() {
        val groupId = groupId.value ?: return
        viewModelScope.launch {
            runCatching {
                assignmentRuntime.cancelGroup(groupId)
                dispatcher.cancelGroup(groupId)
                assignments.cancelGroup(groupId)
                orchestrator.deleteGroupSessions(groupId)
                groupRepository.clearMessages(groupId)
                _exportFile.value = null
            }
                .onFailure { _notices.tryEmit("清空失败：${it.message}") }
        }
    }

    suspend fun continueAssignment(id: String, instruction: String, requestId: String) {
        assignmentRuntime.continueTask(id, requireNotNull(groupId.value), instruction, requestId)
    }

    fun exportDiagnostics() {
        val groupId = groupId.value ?: return
        if (_uiState.value.exporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(exporting = true) }
            runCatching {
                val dir = File(context.cacheDir, "bot-diagnostics").apply { mkdirs() }
                val rawName = _uiState.value.group?.name ?: groupId.take(8)
                val safeName = rawName.replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
                val target = File(dir, "group-$safeName-${System.currentTimeMillis()}.md")
                exporter.exportGroup(groupId, target)
                target
            }.onSuccess {
                _exportFile.value = it
                _notices.tryEmit(context.getString(R.string.fbot_diagnostics_exported))
            }.onFailure {
                _notices.tryEmit(context.getString(R.string.fbot_diagnostics_failed, it.message))
            }
            _uiState.update { it.copy(exporting = false) }
        }
    }

    fun consumeExportFile() {
        _exportFile.value = null
    }

    fun stop() {
        val groupId = groupId.value ?: return
        if (_uiState.value.stopping) return
        viewModelScope.launch {
            _uiState.update { it.copy(stopping = true) }
            val background = activeAssignments.value
            // 三个取消互不依赖：任一失败不能跳过其余，否则群会「假停」；失败信息合并上报。
            val failures = listOfNotNull(
                runCatching { assignmentRuntime.cancelGroup(groupId) }.exceptionOrNull(),
                runCatching { dispatcher.cancelGroup(groupId) }.exceptionOrNull(),
                runCatching { assignments.cancelGroup(groupId) }.exceptionOrNull(),
            )
            failures.firstOrNull()?.let { _notices.tryEmit(context.getString(R.string.fbot_stop_failed, it.message)) }
            if (background.isNotEmpty()) {
                val names = background.joinToString("、") { it.botName }
                runCatching { dispatcher.postSystemNotification(groupId, context.getString(R.string.fbot_assignment_stopped, names)) }
            }
            _uiState.update { it.copy(stopping = false) }
        }
    }

    fun cancelAssignment(taskId: String) {
        viewModelScope.launch {
            runCatching { assignments.cancel(taskId) }
                .onSuccess { _notices.tryEmit(context.getString(R.string.fbot_work_cancelled)) }
                .onFailure { _notices.tryEmit(context.getString(R.string.fbot_work_cancel_failed, it.message.orEmpty())) }
        }
    }

    fun saveMembers(selectedIds: Set<String>) {
        val groupId = groupId.value ?: return
        viewModelScope.launch {
            runCatching {
                val currentMembers = groupRepository.getMembers(groupId)
                val current = currentMembers.map { it.id }.toSet()
                (selectedIds - current).forEachIndexed { index, id -> groupRepository.addMember(groupId, id, currentMembers.size + index) }
                (current - selectedIds).forEach { id -> groupRepository.removeMember(groupId, id) }
            }.onSuccess { _notices.tryEmit("群成员已更新") }
                .onFailure { _notices.tryEmit("更新成员失败：${it.message}") }
        }
    }
}
