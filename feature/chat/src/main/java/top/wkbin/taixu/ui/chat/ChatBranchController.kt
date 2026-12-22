package top.wkbin.taixu.ui.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.harness.checkpoint.SessionForkConversationRewinder
import top.wkbin.taixu.harness.events.HarnessEvent
import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranch
import top.wkbin.taixu.harness.session.ConversationBranchMigration
import top.wkbin.taixu.harness.session.ConversationBranchTreeService
import top.wkbin.taixu.harness.session.InteractiveSessionControl
import top.wkbin.taixu.harness.session.LaneManager
import top.wkbin.taixu.harness.session.SessionTreeStore

private data class BranchProjectionKey(
    val sessionId: String,
    val messageRevision: Pair<Int, String?>,
    val refresh: Int,
    val eventRevision: Pair<Int, Int>,
)

private data class BranchTreeKey(
    val sessionId: String,
    val sessionsRevision: Int,
    val messageRevision: Pair<Int, String?>,
    val refresh: Int,
    val eventRevision: Pair<Int, Int>,
)

/**
 * 会话分支与消息候选控制器。
 *
 * - [branches]：旧投影，仅继续供子智能体卡片使用（子智能体不进分支图）；
 * - [branchTree]：独立会话分支树（节点 = 会话，父子关系来自 parentSessionId）；
 * - [messageVariants]：消息级候选切换信息（回答重新生成 / 用户消息编辑），不进分支树。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatBranchController(
    private val scope: CoroutineScope,
    private val harnessLoop: InteractiveSessionControl,
    private val sessionDao: HarnessSessionRepository,
    private val runtimeRepository: HarnessRuntimeRepository,
    private val laneManager: LaneManager,
    private val branchTreeService: ConversationBranchTreeService,
    private val migration: ConversationBranchMigration,
    private val forker: SessionForkConversationRewinder,
    private val sessionStartup: ChatSessionStartup,
    runtimeEvents: StateFlow<List<HarnessEvent>>,
    private val notice: (String) -> Unit,
) {
    private val refresh = MutableStateFlow(0)
    private val branchMutex = Mutex()
    private val messageRevision = harnessLoop.messages
        .map { list -> list.size to list.lastOrNull()?.id }
        .distinctUntilChanged()
    private val eventRevision = runtimeEvents
        .map { events -> events.size to (events.lastOrNull()?.hashCode() ?: 0) }
        .distinctUntilChanged()

    /** 旧分支投影：保留给子智能体协同卡片；会话分支 UI 已改用 [branchTree]。 */
    val branches: StateFlow<List<ConversationBranch>> = combine(
        harnessLoop.currentSessionId,
        messageRevision,
        refresh,
        eventRevision,
    ) { sessionId, messageRev, refreshValue, eventRev ->
        BranchProjectionKey(sessionId, messageRev, refreshValue, eventRev)
    }.distinctUntilChanged().mapLatest { key ->
        if (key.sessionId.isBlank()) emptyList()
        else try {
            laneManager.branches(key.sessionId)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 独立会话分支树：根会话 + 克隆出的分支会话。 */
    val branchTree: StateFlow<List<BranchTreeNode>> = combine(
        harnessLoop.currentSessionId,
        sessionDao.observeAll(),
        messageRevision,
        refresh,
        eventRevision,
    ) { sessionId, sessions, messageRev, refreshValue, eventRev ->
        val title = sessions.firstOrNull { it.id == sessionId }?.title.orEmpty()
        BranchTreeKey(sessionId, sessions.fold(0) { acc, item -> 31 * acc + (item.id + item.title + item.updatedAt + item.parentSessionId).hashCode() }, messageRev, refreshValue, eventRev) to title
    }.distinctUntilChanged().mapLatest { (key, title) ->
        if (key.sessionId.isBlank()) emptyList()
        else try {
            branchTreeService.tree(key.sessionId, title)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        // 首次进入聊天/分支树时触发旧 branch:* lane 幂等迁移。
        if (!BranchMigrationGuard.completed) scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    branchMutex.withLock { migration.migrateAllWithResult() }
                }
                if (result.failed == 0) BranchMigrationGuard.completed = true
                else notice("部分旧分支迁移失败（${result.failed} 个会话），稍后将重试")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notice("旧分支迁移失败：${e.message ?: "unknown"}")
            }
            refresh.value++
        }
    }

    /** 从当前会话的指定消息创建分支：克隆一条独立新会话并自动打开。 */
    fun createBranch(messageId: String, displayName: String) {
        val sourceSessionId = harnessLoop.currentSessionId.value
        if (sourceSessionId.isBlank()) return
        if (harnessLoop.running.value) {
            notice("正在运行，结束或停止后再创建分支")
            return
        }
        val title = displayName.trim().take(48).ifBlank { ConversationBranchTreeService.DEFAULT_BRANCH_NAME }
        sessionStartup.select(scope) {
            withContext(Dispatchers.IO) {
                branchMutex.withLock {
                    if (harnessLoop.running.value) {
                        notice("正在运行，结束或停止后再创建分支")
                        return@withLock
                    }
                    runCatching {
                        val newId = forker.forkBranchSession(
                            sourceSessionId = sourceSessionId,
                            atEntryId = messageId,
                            titleOverride = title,
                            parentSessionId = sourceSessionId,
                            originEntryId = messageId,
                        ) ?: error("这条消息没有可复制的对话")
                        harnessLoop.loadSession(newId)
                        notice("已创建分支会话")
                        refresh.value++
                    }.onFailure { failure ->
                        if (failure is CancellationException) throw failure
                        notice("创建分支失败：${failure.message ?: "unknown"}")
                    }
                }
            }
        }
    }

    /** 打开分支树中的目标会话（切换分支 = 切换独立会话）。 */
    fun switchBranch(nodeSessionId: String) {
        val current = harnessLoop.currentSessionId.value
        if (nodeSessionId.isBlank() || nodeSessionId == current) return
        if (harnessLoop.running.value) {
            notice("正在运行，结束或停止后再切换分支")
            return
        }
        sessionStartup.select(scope) {
            branchMutex.withLock {
                if (harnessLoop.running.value) {
                    notice("正在运行，结束或停止后再切换分支")
                    return@withLock
                }
                runCatching {
                    harnessLoop.loadSession(nodeSessionId)
                    refresh.value++
                }.onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    notice("切换分支失败：${failure.message ?: "unknown"}")
                }
            }
        }
    }

    /** 在分支树节点对应会话的当前上下文上创建子分支会话。 */
    fun createChildBranch(parentNodeId: String, displayName: String) {
        val sourceSessionId = parentNodeId.ifBlank { harnessLoop.currentSessionId.value }
        if (sourceSessionId.isBlank()) return
        if (harnessLoop.running.value && sourceSessionId == harnessLoop.currentSessionId.value) {
            notice("正在运行，结束或停止后再创建分支")
            return
        }
        val title = displayName.trim().take(48).ifBlank { ConversationBranchTreeService.DEFAULT_BRANCH_NAME }
        sessionStartup.select(scope) {
            withContext(Dispatchers.IO) {
                branchMutex.withLock {
                    if (harnessLoop.running.value && sourceSessionId == harnessLoop.currentSessionId.value) {
                        notice("正在运行，结束或停止后再创建分支")
                        return@withLock
                    }
                    runCatching {
                        val leafId = runtimeRepository.findLane(sourceSessionId, SessionTreeStore.MAIN_LANE)?.leafId
                        val newId = forker.forkBranchSession(
                            sourceSessionId = sourceSessionId,
                            atEntryId = leafId,
                            titleOverride = title,
                            parentSessionId = sourceSessionId,
                            originEntryId = leafId,
                            allowEmpty = true,
                        ) ?: error("无法复制该会话")
                        harnessLoop.loadSession(newId)
                        notice("已创建分支会话")
                        refresh.value++
                    }.onFailure { failure ->
                        if (failure is CancellationException) throw failure
                        notice("创建分支失败：${failure.message ?: "unknown"}")
                    }
                }
            }
        }
    }

    /** 重命名分支节点对应的独立会话。 */
    fun renameBranch(nodeSessionId: String, displayName: String) {
        val sessionId = nodeSessionId.ifBlank { harnessLoop.currentSessionId.value }
        if (sessionId.isBlank()) return
        val title = displayName.trim().take(48)
        if (title.isEmpty()) {
            notice("重命名失败：名称为空")
            return
        }
        scope.launch {
            branchMutex.withLock {
                try {
                    sessionDao.rename(sessionId, title, System.currentTimeMillis())
                    refresh.value++
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    notice("重命名失败：${e.message ?: "unknown"}")
                }
            }
        }
    }

    /** 删除分支会话：子会话重挂与失效追溯由 HarnessLoop.deleteSession 统一处理。 */
    fun deleteBranch(nodeSessionId: String) {
        if (nodeSessionId.isBlank() || nodeSessionId == harnessLoop.currentSessionId.value) {
            notice("当前会话不能在这里删除")
            return
        }
        if (harnessLoop.running.value) {
            notice("正在运行，无法删除分支")
            return
        }
        scope.launch {
            branchMutex.withLock {
                if (nodeSessionId == harnessLoop.currentSessionId.value) {
                    notice("当前会话不能在这里删除")
                    return@withLock
                }
                try {
                    val target = sessionDao.findById(nodeSessionId)
                    if (target == null) {
                        notice("无法删除：分支会话不存在")
                        return@withLock
                    }
                    if (target.parentSessionId == null) {
                        notice("无法删除根会话")
                        return@withLock
                    }
                    if (runtimeRepository.findLane(nodeSessionId, SessionTreeStore.MAIN_LANE)?.currentOperationId != null) {
                        notice("目标会话正在运行，无法删除分支")
                        return@withLock
                    }
                    harnessLoop.deleteSession(nodeSessionId)
                    refresh.value++
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    notice("删除分支失败：${e.message ?: "unknown"}")
                }
            }
        }
    }


}

private object BranchMigrationGuard {
    @Volatile var completed = false
}
