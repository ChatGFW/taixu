package top.wkbin.taixu.core.database

import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** Persistence port used by the harness runtime; feature modules never depend on its DAO. */
interface HarnessRuntimeRepository : HarnessQueueEditingRepository {
    suspend fun ensureLane(sessionId: String, laneName: String, atEntryId: String? = null): HarnessLaneEntity
    suspend fun findLane(sessionId: String, laneName: String): HarnessLaneEntity?
    fun observeLanes(sessionId: String): Flow<List<HarnessLaneEntity>>
    /** 读取会话级分支游标（活动分支 + 主线寄存叶）；默认实现回退 main，兼容测试替身。 */
    suspend fun deleteLane(sessionId: String, laneName: String): Boolean = false
    suspend fun listEntries(sessionId: String): List<HarnessEntryEntity>
    suspend fun listEntryHeaders(sessionId: String): List<HarnessEntryHeader> =
        listEntries(sessionId).map { HarnessEntryHeader(it.sequence, it.id, it.parentId, it.createdAt, it.entryType, it.customType) }
    suspend fun listEntriesInRange(start: Long?, end: Long?): List<HarnessEntryEntity>
    suspend fun countEntriesInRange(start: Long?, end: Long?): Int

    /**
     * 用量统计用：按 (sessionId, customType) 聚合，不把 payloadJson 带进内存。
     * 见 HarnessRuntimeDao.aggregateUsageInRange 的说明（2026-09-14 OOM 事故）。
     */
    suspend fun aggregateUsageInRange(start: Long?, end: Long?): List<UsageAggregateRow>

    /**
     * 用量统计用：按 (本地日, sessionId, customType) 聚合条目数与 token 标量。
     * [tzOffsetMs] 与 StatsRepository 使用的 [java.time.ZoneId] 偏移一致。
     */
    suspend fun aggregateDailyCounts(start: Long?, end: Long?, tzOffsetMs: Long): List<DailyCountRow>

    /**
     * 用量统计用：账本按 (本地日, provider, model) 聚合。
     * 与 [aggregateUsageInRange] 不同，这里读的是真实计量值、能给出推理 token 与缓存读写分列；
     * 三个过滤参数均可选，传 null 表示该维度不限定，全传 null 即整体口径。
     */
    suspend fun aggregateUsageLedger(
        start: Long?,
        end: Long?,
        tzOffsetMs: Long,
        modelId: String?,
        provider: String?,
        sessionId: String?,
    ): List<UsageLedgerRow>

    /** 用量统计用：账本按 (sessionId, provider, model) 聚合，服务会话维度的拆分与取值列表。 */
    suspend fun aggregateUsageLedgerBySession(
        start: Long?,
        end: Long?,
        modelId: String?,
        provider: String?,
        sessionId: String?,
    ): List<UsageLedgerSessionRow>

    /** 用量统计用：账本最近若干次调用明细（倒序），供界面下钻。 */
    suspend fun listRecentUsage(
        start: Long?,
        end: Long?,
        limit: Int,
        modelId: String?,
        provider: String?,
        sessionId: String?,
    ): List<HarnessUsageEntity>

    /** 账本按 (botId, provider, model) 聚合，服务 Bot 维度报表与取值列表。 */
    suspend fun aggregateUsageLedgerByBot(start: Long?, end: Long?, sessionId: String?): List<UsageLedgerBotRow>

    /** Bot 作用域下的按日聚合（sessionIds 为空时返回空，不下发 SQL）。 */
    suspend fun aggregateUsageLedgerForSessions(start: Long?, end: Long?, tzOffsetMs: Long, sessionIds: List<String>): List<UsageLedgerRow>

    /** Bot 作用域下的最近调用明细；sessionIds 为空时返回空。 */
    suspend fun listRecentUsageForSessions(start: Long?, end: Long?, limit: Int, sessionIds: List<String>): List<HarnessUsageEntity>
    suspend fun branch(sessionId: String, leafId: String?): List<HarnessEntryEntity>
    suspend fun branchTail(sessionId: String, leafId: String?, limit: Int): List<HarnessEntryEntity> {
        require(limit > 0) { "Branch tail limit must be positive" }
        return branch(sessionId, leafId).takeLast(limit)
    }
    suspend fun branchWindow(sessionId: String, leafId: String?, minSequence: Long): List<HarnessEntryEntity> =
        branch(sessionId, leafId).filter { it.sequence >= minSequence || it.entryType == "recall_context" }
    suspend fun branchMessagesFrom(sessionId: String, leafId: String?, minSequence: Long, limit: Int): List<HarnessEntryEntity> =
        branch(sessionId, leafId).filter { it.sequence >= minSequence && it.entryType == "message" }.takeLast(limit)
    suspend fun latestBranchEntryOfType(sessionId: String, leafId: String?, entryType: String): HarnessEntryEntity? =
        branch(sessionId, leafId).lastOrNull { it.entryType == entryType }
    suspend fun searchBranch(sessionId: String, leafId: String?, query: String, limit: Int): List<HarnessEntryEntity> =
        branch(sessionId, leafId).asReversed().filter { it.entryType == "message" && it.payloadJson.contains(query, ignoreCase = true) }.take(limit)
    /** 跨会话消息正文全文搜索（LIKE 通配符转义由实现负责）。 */
    suspend fun searchMessages(query: String, limit: Int = 30): List<MessageSearchHitRow> =
        error("Message search is not supported by this repository")
    suspend fun branchEntryAt(sessionId: String, leafId: String?, index: Int): HarnessEntryEntity? =
        branch(sessionId, leafId).filter { it.entryType == "message" }.getOrNull(index)
    suspend fun findEntry(sessionId: String, entryId: String): HarnessEntryEntity? =
        listEntries(sessionId).firstOrNull { it.id == entryId }
    suspend fun findEntriesByIds(ids: List<String>): List<HarnessEntryEntity> = emptyList()
    suspend fun appendToLane(sessionId: String, laneName: String, entry: HarnessEntryEntity)
    suspend fun moveLane(sessionId: String, laneName: String, leafId: String?)
    suspend fun clearLaneOperation(sessionId: String, laneName: String)
    suspend fun findOperation(operationId: String): HarnessOperationEntity?
    suspend fun listActiveOperations(sessionId: String): List<HarnessOperationEntity>
    suspend fun acceptOperation(entry: HarnessEntryEntity, lane: HarnessLaneEntity, operation: HarnessOperationEntity)
    suspend fun acceptQueuedOperation(queueItemId: String, entry: HarnessEntryEntity, lane: HarnessLaneEntity, operation: HarnessOperationEntity)
    /** Atomically claims a queued task with its full input and operation, including queue consumption. */
    suspend fun acceptTaskOperation(taskId: String, entry: HarnessEntryEntity, lane: HarnessLaneEntity,
        operation: HarnessOperationEntity, queueItemId: String? = null) {
        error("Atomic task admission is not supported by this repository")
    }
    /** Ends a leftover run and starts its successor, with optional input, in one transaction. */
    suspend fun acceptRunTakeover(queueItemId: String?, entry: HarnessEntryEntity?, lane: HarnessLaneEntity,
        operation: HarnessOperationEntity, previousLane: HarnessLaneEntity,
        previousResult: HarnessLaneResultEntity?, taskId: String?) {
        error("Atomic run takeover is not supported by this repository")
    }
    suspend fun beginOperation(lane: HarnessLaneEntity, operation: HarnessOperationEntity)
    suspend fun saveOperation(operation: HarnessOperationEntity)
    suspend fun settleEffect(entry: HarnessEntryEntity?, usage: HarnessUsageEntity?, operation: HarnessOperationEntity, lane: HarnessLaneEntity)
    suspend fun finishOperation(result: HarnessLaneResultEntity, lane: HarnessLaneEntity)
    suspend fun completeTaskOperation(taskId: String, result: HarnessLaneResultEntity,
        expectedLane: HarnessLaneEntity, delivery: HarnessEntryEntity) {
        error("Atomic task delivery is not supported by this repository")
    }
    suspend fun enqueue(item: HarnessQueueItemEntity)
    suspend fun listQueue(sessionId: String, laneName: String, queueType: String): List<HarnessQueueItemEntity>
    suspend fun listAllQueues(sessionId: String, laneName: String): List<HarnessQueueItemEntity>
    suspend fun cancelQueued(itemId: String)
    suspend fun clearQueue(sessionId: String, laneName: String, queueType: String)
    /** Moves every item of [fromType] to [toType] without rewriting payload or createdAt. */
    suspend fun retargetQueue(sessionId: String, laneName: String, fromType: String, toType: String): Int =
        error("Queue retarget is not supported by this repository")
    suspend fun consumeQueued(itemId: String, entry: HarnessEntryEntity, lane: HarnessLaneEntity)
    suspend fun recordUsage(usage: HarnessUsageEntity)
    suspend fun listUsage(sessionId: String): List<HarnessUsageEntity>
    suspend fun deleteSessionData(sessionId: String)
}
