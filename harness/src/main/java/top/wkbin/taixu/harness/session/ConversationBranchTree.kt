package top.wkbin.taixu.harness.session

import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository

/** 分支树画布节点：一个会话（根会话或独立克隆分支会话）为一个节点。 */
data class BranchTreeNode(
    /** 节点唯一键：独立会话 id（保留旧字段名以减少画布调用方改动）。 */
    val laneName: String,
    /** 画布显示名（会话标题）。 */
    val name: String,
    /** 父会话 id；根节点为 null。 */
    val parentName: String?,
    val kind: ConversationBranchKind,
    val leafId: String?,
    val isCurrent: Boolean,
    val isBusy: Boolean,
    val faulted: Boolean,
    /** 当前会话路径上的消息条目数（entryType=message）。 */
    val messageCount: Int,
    /** 当前会话路径上的工具调用数（customType=tool_call）。 */
    val toolCallCount: Int,
    val updatedAt: Long,
    /** 该会话路径上最近一条用户消息（节点卡片预览，过长由 UI 省略）。 */
    val lastUserMessage: String = "",
)

private data class PreparedBranchNode(
    val session: HarnessSessionEntity,
    val isRoot: Boolean,
    val mainLane: HarnessLaneEntity?,
    val leafId: String?,
    val path: List<top.wkbin.taixu.core.database.HarnessEntryHeader>,
    val lastUserHeaderId: String?,
)

/**
 * 独立会话分支树：节点为会话，父子关系来自 `harness_sessions.parentSessionId`。
 * 分支创建 = 克隆新会话，不再在单个会话内维护 lane 游标。
 */
class ConversationBranchTreeService(
    private val repository: HarnessRuntimeRepository,
    private val treeStore: SessionTreeStore,
    private val sessionDao: HarnessSessionRepository,
) {
    suspend fun tree(currentSessionId: String, sessionTitle: String = ""): List<BranchTreeNode> {
        val sessions = sessionDao.listAll()
        val current = sessions.firstOrNull { it.id == currentSessionId } ?: return emptyList()
        val sessionById = sessions.associateBy { it.id }
        val rootId = resolveRootId(current, sessionById)
        val family = sessions.filter { belongsToFamily(it, rootId, sessionById) }
        if (family.isEmpty()) return emptyList()
        val ordered = family.sortedWith(
            compareBy<HarnessSessionEntity>({ if (it.id == rootId) 0 else 1 }, { it.createdAt }, { it.id })
        )
        val familyIds = family.mapTo(HashSet()) { it.id }
        val prepared = ordered.map { session ->
            val isRoot = session.id == rootId
            val mainLane = repository.findLane(session.id, SessionTreeStore.MAIN_LANE)
            val leafId = mainLane?.leafId
            val headers = repository.listEntryHeaders(session.id)
            val headerMap = headers.associateBy { it.id }
            val path = if (leafId == null) emptyList() else BranchHeaderTree.buildPath(leafId, headerMap)
            val lastUserHeaderId = path.lastOrNull { it.entryType == "message" && it.customType == "user" }?.id
            PreparedBranchNode(session, isRoot, mainLane, leafId, path, lastUserHeaderId)
        }
        val decodedUsers = repository.findEntriesByIds(prepared.mapNotNull { it.lastUserHeaderId }.distinct())
            .associate { entry ->
                entry.id to (runCatching { treeStore.decode(entry) }.getOrNull() as? top.wkbin.taixu.harness.UserMessage)
            }
        val result = ArrayList<BranchTreeNode>(prepared.size)
        prepared.forEach { item ->
            val session = item.session
            val lastUser = item.lastUserHeaderId?.let { decodedUsers[it] }?.text?.replace('\n', ' ')?.trim()?.take(120).orEmpty()
            val displayName = session.title.trim().takeIf { it.isNotEmpty() }
                ?: if (item.isRoot && sessionTitle.isNotBlank()) sessionTitle.trim() else if (item.isRoot) "新会话" else DEFAULT_BRANCH_NAME
            val parent = if (item.isRoot) null else session.parentSessionId?.takeIf { it in familyIds } ?: rootId
            result += BranchTreeNode(
                laneName = session.id,
                name = displayName,
                parentName = parent,
                kind = if (item.isRoot) ConversationBranchKind.MAIN else ConversationBranchKind.BRANCH,
                leafId = item.leafId,
                isCurrent = session.id == currentSessionId,
                isBusy = item.mainLane?.currentOperationId != null,
                faulted = item.mainLane?.faulted == true,
                messageCount = item.path.count { it.entryType == "message" },
                toolCallCount = item.path.count { it.customType == "tool_call" },
                updatedAt = item.path.lastOrNull()?.createdAt ?: session.updatedAt,
                lastUserMessage = lastUser,
            )
        }
        return result
    }

    suspend fun sessionParentId(sessionId: String): String? = sessionDao.findById(sessionId)?.parentSessionId

    private fun resolveRootId(current: HarnessSessionEntity, byId: Map<String, HarnessSessionEntity>): String {
        var id = current.id
        var guard = 0
        val seen = HashSet<String>()
        while (guard++ <= byId.size && seen.add(id)) {
            val parent = byId[id]?.parentSessionId ?: break
            if (parent !in byId) break
            id = parent
        }
        return id
    }

    private fun belongsToFamily(session: HarnessSessionEntity, rootId: String, byId: Map<String, HarnessSessionEntity>): Boolean {
        if (session.id == rootId) return true
        var id: String? = session.id
        val seen = HashSet<String>()
        var guard = 0
        while (id != null && guard++ <= byId.size && seen.add(id)) {
            if (id == rootId) return true
            id = byId[id]?.parentSessionId
        }
        return false
    }

    companion object {
        const val BRANCH_PREFIX = "branch:"
        private const val MAX_NAME_LENGTH = 48
        const val DEFAULT_BRANCH_NAME = "新分支"

        /** 旧数据 displayName 为空时从 lane 名解析；新分支一定写入 displayName。 */
        fun laneDisplayName(lane: HarnessLaneEntity): String {
            if (!lane.name.startsWith(BRANCH_PREFIX)) return "主线"
            val legacy = lane.name.removePrefix(BRANCH_PREFIX)
            val slug = if (legacy.contains(':')) legacy.substringAfter(':') else ""
            return slug.replace('-', ' ').trim().takeIf { it.isNotEmpty() }?.take(MAX_NAME_LENGTH) ?: DEFAULT_BRANCH_NAME
        }
    }
}
