package top.wkbin.taixu.harness.checkpoint

import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository

/**
 * [ConversationRewinder] 默认实现：在目标轮的用户消息边界处派生新会话。
 *
 * - 由 [CheckpointStore.anchorMessageIdOf] 拿到该轮用户消息 entry id（锚点）；
 * - 新会话复制主 lane 分支上锚点之前的全部消息（id 重映射、parentId 链重建），
 *   即"撤回该轮及之后对话"——原会话保持不动（会话树本就不可变，丢弃的分支仍留存）；
 * - 新会话继承原会话的模型/工作区/工程类型/审批模式，用户可直接续聊。
 *
 * 另提供 [forkAtEntry]：把会话内任意分支节点的当前上下文复制为一条侧栏可见的新会话
 * （会话分支「转为新会话」），原会话/原分支保持不变。
 */
class SessionForkConversationRewinder(
    private val sessionDao: HarnessSessionRepository,
    private val runtimeRepo: HarnessRuntimeRepository,
    private val checkpointStore: CheckpointStore,
    private val transactionRunner: top.wkbin.taixu.core.database.HarnessTransactionRunner? = null,
) : ConversationRewinder {

    override suspend fun rewindConversation(sessionId: String, turn: Int): String? {
        val source = sessionDao.findById(sessionId) ?: return null
        val anchorMessageId = checkpointStore.anchorMessageIdOf(sessionId, turn) ?: return null
        val lane = runtimeRepo.ensureLane(sessionId, MAIN_LANE)
        val entries = runtimeRepo.branch(sessionId, lane.leafId)
        val anchorIndex = entries.indexOfFirst { it.id == anchorMessageId }
        // 锚点必须是当前分支上的消息；锚点前无内容则无可回退
        if (anchorIndex <= 0) return null
        val keep = entries.subList(0, anchorIndex)
        return copyBranchToNewSession(source, keep, "${source.title} · 回退分支")
    }

    /**
     * 将 [atEntryId] 所在路径（根→锚点，含锚点）复制为一条新会话，供分支「转为新会话」使用。
     * 新会话在侧栏可见，默认激活 main 分支；原会话与分支游标不动。
     */
    suspend fun forkAtEntry(sessionId: String, atEntryId: String?, titleOverride: String? = null): String? {
        val source = sessionDao.findById(sessionId) ?: return null
        val entries = atEntryId?.let { runtimeRepo.branch(sessionId, it) }.orEmpty()
        val title = titleOverride?.trim()?.take(60)?.takeIf { it.isNotEmpty() }
            ?: "${source.title} · 分支"
        return copyBranchToNewSession(source, entries, title)
    }

    /**
     * 创建独立分支会话：克隆 [sourceSessionId] 在 [atEntryId] 的路径为一条侧栏可见的新会话，
     * 并记录父会话关系供分支树展示。空路径仅在 [allowEmpty] 时创建空会话。
     */
    suspend fun forkBranchSession(
        sourceSessionId: String,
        atEntryId: String?,
        titleOverride: String? = null,
        parentSessionId: String? = null,
        originEntryId: String? = atEntryId,
        sourceLane: String? = null,
        allowEmpty: Boolean = atEntryId == null,
    ): String? {
        val source = sessionDao.findById(sourceSessionId) ?: return null
        val entries = atEntryId?.let { runtimeRepo.branch(sourceSessionId, it) }.orEmpty()
        if (entries.isEmpty() && !allowEmpty) return null
        val title = titleOverride?.trim()?.take(60)?.takeIf { it.isNotEmpty() }
            ?: "${source.title} · 分支"
        return copyBranchToNewSession(
            source = source,
            entries = entries,
            title = title,
            parentSessionId = parentSessionId,
            branchOriginEntryId = originEntryId,
            branchSourceLane = sourceLane,
        )
    }

    private suspend fun copyBranchToNewSession(
        source: HarnessSessionEntity,
        entries: List<top.wkbin.taixu.core.database.HarnessEntryEntity>,
        title: String,
        parentSessionId: String? = null,
        branchOriginEntryId: String? = null,
        branchSourceLane: String? = null,
    ): String {
        val now = System.currentTimeMillis()
        val forkedSessionId = UUID.randomUUID().toString()
        val create: suspend () -> Unit = {
            sessionDao.upsert(
                source.copy(
                    id = forkedSessionId,
                    title = title,
                    createdAt = now,
                    updatedAt = now,
                    pinnedAt = 0,
                    parentSessionId = parentSessionId,
                    branchOriginEntryId = branchOriginEntryId,
                    branchSourceLane = branchSourceLane,
                ),
            )
            runtimeRepo.ensureLane(forkedSessionId, MAIN_LANE)
            // 复制目标分支（线性 parentId 链），entry id 全局唯一 → 全部换新并重映射父链与 payload 内引用
            val idRemap = LinkedHashMap<String, String>(entries.size * 2)
            entries.forEach { entry -> idRemap[entry.id] = UUID.randomUUID().toString() }
            for (entry in entries) {
                val newEntryId = idRemap.getValue(entry.id)
                runtimeRepo.appendToLane(
                    forkedSessionId,
                    MAIN_LANE,
                    entry.copy(
                        sequence = 0,
                        id = newEntryId,
                        sessionId = forkedSessionId,
                        parentId = entry.parentId?.let { idRemap[it] },
                        customType = remapCustomType(entry.customType, idRemap),
                        payloadJson = remapPayloadIds(entry.payloadJson, idRemap),
                    ),
                )
            }
        }
        try {
            if (transactionRunner != null) transactionRunner.run { create() } else create()
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { runtimeRepo.deleteSessionData(forkedSessionId) }
                runCatching { sessionDao.deleteSession(forkedSessionId) }
            }
            throw t
        }
        return forkedSessionId
    }

    private fun remapCustomType(customType: String?, idRemap: Map<String, String>): String? {
        val raw = customType ?: return null
        if (raw.isBlank() || idRemap.isEmpty()) return raw
        var out = raw
        idRemap.forEach { (oldId, newId) -> if (out.contains(oldId)) out = out.replace(oldId, newId) }
        return out
    }

    private fun remapPayloadIds(payloadJson: String, idRemap: Map<String, String>): String {
        if (payloadJson.isBlank() || idRemap.isEmpty()) return payloadJson
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(payloadJson) }.getOrNull()
            ?: return payloadJson
        fun walk(element: kotlinx.serialization.json.JsonElement, key: String?): kotlinx.serialization.json.JsonElement =
            when (element) {
                is kotlinx.serialization.json.JsonPrimitive -> if (key in ID_KEYS && element.isString) {
                    idRemap[element.content]?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: element
                } else element
                is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(
                    element.mapValues { (childKey, value) -> walk(value, childKey) }
                )
                is kotlinx.serialization.json.JsonArray -> if (key in ID_LIST_KEYS) {
                    kotlinx.serialization.json.JsonArray(element.map { item ->
                        if (item is kotlinx.serialization.json.JsonPrimitive && item.isString) {
                            idRemap[item.content]?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: item
                        } else walk(item, key)
                    })
                } else kotlinx.serialization.json.JsonArray(element.map { walk(it, key) })
                else -> element
            }
        return runCatching {
            kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.json.JsonElement.serializer(),
                walk(root, null),
            )
        }.getOrDefault(payloadJson)
    }



    private companion object {
        const val MAIN_LANE = "main"
    }
}

private val ID_KEYS = setOf(
    "id", "parentId", "replyTo", "messageId", "entryId", "messageEntryId",
    "toolCallId", "sourceEntryId", "targetEntryId", "rootId", "leafId",
    "anchorId", "assistantMessageId", "userMessageId", "callId", "resultEntryId", "sourceLeafId", "fromLeafId",
)
private val ID_LIST_KEYS = setOf("messageIds", "entryIds", "ids", "replyToIds")
