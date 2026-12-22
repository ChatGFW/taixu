package top.wkbin.taixu.harness.checkpoint

import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.harness.session.ConversationBranchMigration
import top.wkbin.taixu.harness.session.SessionTreeStore
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.core.database.HarnessEntryEntity
import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.core.database.HarnessOperationEntity
import top.wkbin.taixu.core.database.HarnessQueueItemEntity
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.UsageLedgerSessionRow
import top.wkbin.taixu.core.database.UsageLedgerRow
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.core.database.HarnessUsageEntity
import top.wkbin.taixu.core.database.UsageLedgerBotRow
import top.wkbin.taixu.harness.WorkspaceFileAccess
import top.wkbin.taixu.core.database.DailyCountRow
import top.wkbin.taixu.core.database.HarnessLaneResultEntity
import top.wkbin.taixu.core.database.UsageAggregateRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionForkConversationRewinderTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    // ---- 测试基建：内存版会话树 ----

    private class FakeSessionRepository : HarnessSessionRepository {
        val sessions = LinkedHashMap<String, HarnessSessionEntity>()
        val upserts = mutableListOf<String>()

        override fun observeAll(): Flow<List<HarnessSessionEntity>> = flowOf(sessions.values.toList())
        override suspend fun findById(id: String) = sessions[id]
        override suspend fun upsert(session: HarnessSessionEntity) {
            sessions[session.id] = session
            upserts += session.id
        }

        override suspend fun touch(id: String, updatedAt: Long) = Unit
        override suspend fun setPinned(id: String, pinnedAt: Long) = Unit
        override suspend fun rename(id: String, title: String, updatedAt: Long) = Unit
        override suspend fun setApprovalMode(id: String, approvalMode: String, updatedAt: Long) = Unit
        override suspend fun setApprovalModeForAll(approvalMode: String, updatedAt: Long) = Unit
        override suspend fun setRunMode(id: String, runMode: String, updatedAt: Long) = Unit
        override suspend fun setModelSelection(id: String, modelId: String?, modelVariant: String?, updatedAt: Long) = Unit
        override suspend fun deleteSession(id: String) { sessions.remove(id) }
        override suspend fun countInRange(start: Long?, end: Long?): Int = 0
        override suspend fun listAll() = sessions.values.toList()
    }

    private class FakeRuntimeRepository : HarnessRuntimeRepository {
        // 账本聚合（SQL 层）：本 Fake 不模拟聚合语义，返回空列表即可——
        // 这两个测试都不涉及用量统计，与 aggregateUsageInRange 的处理保持一致。
        override suspend fun aggregateUsageLedger(
            start: Long?,
            end: Long?,
            tzOffsetMs: Long,
            modelId: String?,
            provider: String?,
            sessionId: String?,
        ): List<UsageLedgerRow> = emptyList()
        override suspend fun aggregateUsageLedgerByBot(start: Long?, end: Long?, sessionId: String?): List<UsageLedgerBotRow> = emptyList()

        override suspend fun aggregateUsageLedgerForSessions(start: Long?, end: Long?, tzOffsetMs: Long, sessionIds: List<String>): List<UsageLedgerRow> = emptyList()

        override suspend fun listRecentUsageForSessions(start: Long?, end: Long?, limit: Int, sessionIds: List<String>): List<HarnessUsageEntity> = emptyList()

        override suspend fun aggregateUsageLedgerBySession(
            start: Long?,
            end: Long?,
            modelId: String?,
            provider: String?,
            sessionId: String?,
        ): List<UsageLedgerSessionRow> = emptyList()

        override suspend fun listRecentUsage(
            start: Long?,
            end: Long?,
            limit: Int,
            modelId: String?,
            provider: String?,
            sessionId: String?,
        ): List<HarnessUsageEntity> = emptyList()


        val lanes = LinkedHashMap<Pair<String, String>, HarnessLaneEntity>()
        val entries = mutableListOf<HarnessEntryEntity>()

        override suspend fun ensureLane(sessionId: String, laneName: String, atEntryId: String?): HarnessLaneEntity {
            lanes[sessionId to laneName]?.let { return it }
            val lane = HarnessLaneEntity(sessionId = sessionId, name = laneName, leafId = atEntryId, updatedAt = 0L)
            lanes[sessionId to laneName] = lane
            return lane
        }

        override suspend fun findLane(sessionId: String, laneName: String) = lanes[sessionId to laneName]
        override fun observeLanes(sessionId: String): Flow<List<HarnessLaneEntity>> = flowOf(lanes.values.filter { it.sessionId == sessionId })
        override suspend fun listEntries(sessionId: String) = entries.filter { it.sessionId == sessionId }
        override suspend fun listEntriesInRange(start: Long?, end: Long?) =
            entries.filter { (start == null || it.createdAt >= start) && (end == null || it.createdAt < end) }

        override suspend fun countEntriesInRange(start: Long?, end: Long?) = listEntriesInRange(start, end).size

        // 用量聚合（SQL 层）：生产实现走 json_extract + GROUP BY 以避免 OOM。
        // 本 Fake 不模拟聚合语义，返回空列表即可——本测试不涉及用量统计。
        override suspend fun aggregateUsageInRange(start: Long?, end: Long?) =
            emptyList<UsageAggregateRow>()

        override suspend fun aggregateDailyCounts(start: Long?, end: Long?, tzOffsetMs: Long) =
            emptyList<DailyCountRow>()
        override suspend fun branch(sessionId: String, leafId: String?): List<HarnessEntryEntity> {
            if (leafId == null) return emptyList()
            val byId = entries.associateBy { it.id }
            val chain = ArrayList<HarnessEntryEntity>()
            var cursor: String? = leafId
            while (cursor != null) {
                val entry = byId[cursor] ?: error("Missing entry $cursor")
                chain += entry
                cursor = entry.parentId
            }
            return chain.asReversed()
        }

        override suspend fun appendToLane(sessionId: String, laneName: String, entry: HarnessEntryEntity) {
            check(entry.parentId == lanes.getValue(sessionId to laneName).leafId) { "parent mismatch" }
            entries += entry
            lanes[sessionId to laneName] = lanes.getValue(sessionId to laneName).copy(leafId = entry.id)
        }

        override suspend fun moveLane(sessionId: String, laneName: String, leafId: String?) {
            lanes[sessionId to laneName]?.let { lanes[sessionId to laneName] = it.copy(leafId = leafId) }
        }
        override suspend fun deleteLane(sessionId: String, laneName: String): Boolean = lanes.remove(sessionId to laneName) != null
        override suspend fun clearLaneOperation(sessionId: String, laneName: String) = Unit
        override suspend fun findOperation(operationId: String): HarnessOperationEntity? = null
        override suspend fun listActiveOperations(sessionId: String) = emptyList<HarnessOperationEntity>()
        override suspend fun acceptOperation(entry: HarnessEntryEntity, lane: HarnessLaneEntity, operation: HarnessOperationEntity) = Unit
        override suspend fun acceptQueuedOperation(queueItemId: String, entry: HarnessEntryEntity, lane: HarnessLaneEntity, operation: HarnessOperationEntity) = Unit
        override suspend fun beginOperation(lane: HarnessLaneEntity, operation: HarnessOperationEntity) = Unit
        override suspend fun saveOperation(operation: HarnessOperationEntity) = Unit
        override suspend fun settleEffect(entry: HarnessEntryEntity?, usage: HarnessUsageEntity?, operation: HarnessOperationEntity, lane: HarnessLaneEntity) = Unit
        override suspend fun finishOperation(result: HarnessLaneResultEntity, lane: HarnessLaneEntity) = Unit
        override suspend fun enqueue(item: HarnessQueueItemEntity) = Unit
        override suspend fun listQueue(sessionId: String, laneName: String, queueType: String) = emptyList<HarnessQueueItemEntity>()
        override suspend fun listAllQueues(sessionId: String, laneName: String) = emptyList<HarnessQueueItemEntity>()
        override suspend fun cancelQueued(itemId: String) = Unit
        override suspend fun clearQueue(sessionId: String, laneName: String, queueType: String) = Unit
        override suspend fun consumeQueued(itemId: String, entry: HarnessEntryEntity, lane: HarnessLaneEntity) = Unit
        override suspend fun recordUsage(usage: HarnessUsageEntity) = Unit
        override suspend fun listUsage(sessionId: String) = emptyList<HarnessUsageEntity>()
        override suspend fun deleteSessionData(sessionId: String) = Unit
    }

    /** 顺着主 lane 追加一条消息 entry。 */
    private suspend fun appendMessage(
        repo: FakeRuntimeRepository,
        sessionId: String,
        id: String,
        createdAt: Long,
        customType: String = "user",
    ) {
        val entry = HarnessEntryEntity(
            sequence = 0,
            id = id,
            sessionId = sessionId,
            parentId = repo.lanes.getValue(sessionId to "main").leafId,
            createdAt = createdAt,
            entryType = "message",
            customType = customType,
            payloadJson = """{"type":"$customType","id":"$id","createdAt":$createdAt,"text":"m"}""",
        )
        repo.appendToLane(sessionId, "main", entry)
    }

    private fun sourceSession() = HarnessSessionEntity(
        id = "src",
        title = "源会话",
        createdAt = 1L,
        updatedAt = 2L,
        modelId = "m1",
        modelVariant = "v1",
        workspace = "/ws/demo",
    )

    @Test
    fun `fork copies branch prefix before anchor with remapped ids and rebuilt parent chain`() = runBlocking {
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        val store = CheckpointStore()
        sessions.upsert(sourceSession())

        // 会话树：u1 → a1 → u2(turn1 锚点) → a2
        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u1", 10)
        appendMessage(repo, "src", "a1", 11, customType = "assistant")
        appendMessage(repo, "src", "u2", 12)
        appendMessage(repo, "src", "a2", 13, customType = "assistant")

        // turn0 无写触碰不入 checkpoint；只有带锚点的轮才有对话回退
        store.beginTurn("src", "第二轮", "u2")
        store.capture("src", "demo.txt", "old")
        store.beginTurn("src", "第三轮", "a2") // 关闭上一轮（turn0 = 第二轮）

        val rewinder = SessionForkConversationRewinder(sessions, repo, store)
        val forkedId = checkNotNull(rewinder.rewindConversation("src", 0))
        // 新会话：复制 u1、a1（锚点 u2 之前的前缀），entry id 全新、父链重建
        val forked = repo.entries.filter { it.sessionId == forkedId }
        assertEquals(listOf("user", "assistant"), forked.map { it.customType })
        assertTrue(forked.all { it.id !in setOf("u1", "a1", "u2", "a2") })
        assertNull(forked.first().parentId)
        assertEquals(forked[0].id, forked[1].parentId)
        assertEquals(forked.last().id, repo.lanes.getValue(forkedId to "main").leafId)
        // 元数据继承
        val forkedSession = sessions.sessions.getValue(forkedId)
        assertEquals(sourceSession().modelId, forkedSession.modelId)
        assertEquals(sourceSession().workspace, forkedSession.workspace)
        assertTrue(forkedSession.title.contains("回退"))
        // 原会话树不受影响
        assertEquals(4, repo.entries.filter { it.sessionId == "src" }.size)
    }

    @Test
    fun `fork returns null when session anchor or branch prefix is missing`() = runBlocking {
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        val store = CheckpointStore()
        sessions.upsert(sourceSession())

        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u1", 10)
        store.beginTurn("src", "p", "u1")
        store.capture("src", "demo.txt", "old")
        store.beginTurn("src", "p2") // 关闭 turn0

        val rewinder = SessionForkConversationRewinder(sessions, repo, store)
        // 会话不存在
        assertNull(rewinder.rewindConversation("nope", 0))
        // 轮次无锚点（无写触碰的轮不入 checkpoint）
        assertNull(rewinder.rewindConversation("src", 99))
        // 锚点是分支首条消息（前缀为空 → 无可回退）
        assertNull(rewinder.rewindConversation("src", 0))
    }

    @Test
    fun `rewind controller BOTH scope now reports forked session id`() = runBlocking {
        val root = temporaryFolder.newFolder("workspace")
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        val store = CheckpointStore()
        sessions.upsert(sourceSession())

        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u1", 10)
        appendMessage(repo, "src", "a1", 11)
        appendMessage(repo, "src", "u2", 12)

        store.beginTurn("src", "第二轮", "u2")
        store.capture("src", "demo.txt", "old")
        WorkspaceFileAccess(root).write("demo.txt", "new")
        store.beginTurn("src", "第三轮") // 关闭 turn0

        val rewinder = SessionForkConversationRewinder(sessions, repo, store)
        val rc = RewindController(store, WorkspaceFileAccess(root), rewinder)

        val result = rc.commit(rc.prepare("src", 0, RewindScope.BOTH))

        assertFalse(result.partial)
        assertEquals(1, result.filesRestored)
        assertEquals("old", File(root, "demo.txt").readText())
        assertNotNull(result.forkedSessionId)
        assertTrue(sessions.upserts.contains(result.forkedSessionId))
    }

    @Test
    fun `forkBranchSession records parent metadata and remaps payload ids`() = runBlocking {
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        val store = CheckpointStore()
        sessions.upsert(sourceSession())
        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u1", 10)
        val a1 = HarnessEntryEntity(
            sequence = 0,
            id = "a1",
            sessionId = "src",
            parentId = "u1",
            createdAt = 11,
            entryType = "message",
            customType = "assistant",
            payloadJson = """{"id":"a1","replyTo":"u1","text":"see a1 u1"}""",
        )
        repo.appendToLane("src", "main", a1)

        val rewinder = SessionForkConversationRewinder(sessions, repo, store)
        val newId = checkNotNull(
            rewinder.forkBranchSession(
                sourceSessionId = "src",
                atEntryId = "a1",
                titleOverride = "尝试分支",
                parentSessionId = "root-session",
                originEntryId = "a1",
                sourceLane = "branch:legacy",
            )
        )
        val forkedSession = sessions.sessions.getValue(newId)
        assertEquals("尝试分支", forkedSession.title)
        assertEquals("root-session", forkedSession.parentSessionId)
        assertEquals("a1", forkedSession.branchOriginEntryId)
        assertEquals("branch:legacy", forkedSession.branchSourceLane)

        val forked = repo.entries.filter { it.sessionId == newId }
        assertEquals(listOf("user", "assistant"), forked.map { it.customType })
        assertTrue(forked.none { it.id == "u1" || it.id == "a1" })
        assertTrue(forked[1].payloadJson.contains(forked[0].id))
        assertTrue(forked[1].payloadJson.contains("see a1 u1"))
        assertFalse(forked[1].payloadJson.contains("\"id\":\"a1\""))
        assertFalse(forked[1].payloadJson.contains("\"replyTo\":\"u1\""))
    }

    @Test
    fun `legacy branch lane migrates to independent session idempotently`() = runBlocking {
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        sessions.upsert(sourceSession())
        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u1", 10)
        appendMessage(repo, "src", "a1", 11, customType = "assistant")
        repo.ensureLane("src", "branch:legacy", "a1")
        val rewinder = SessionForkConversationRewinder(sessions, repo, CheckpointStore())
        val migration = ConversationBranchMigration(sessions, repo, rewinder)

        assertEquals(1, migration.migrateSession("src"))
        assertFalse(repo.lanes.containsKey("src" to "branch:legacy"))

        val migrated = sessions.listAll().single { it.parentSessionId == "src" }
        assertEquals("legacy", migrated.title)
        assertEquals("branch:legacy", migrated.branchSourceLane)
        val copied = repo.entries.filter { it.sessionId == migrated.id }
        assertEquals(listOf("user", "assistant"), copied.map { it.customType })

        assertEquals(0, migration.migrateSession("src"))
        assertEquals(1, sessions.listAll().count { it.parentSessionId == "src" })
    }

    @Test
    fun `forkBranchSession remaps recall_context customType exactly without mutating message customType`() = runBlocking {
        val sessions = FakeSessionRepository()
        val repo = FakeRuntimeRepository()
        sessions.upsert(sourceSession())
        repo.ensureLane("src", "main")
        appendMessage(repo, "src", "u", 10, customType = "user")
        repo.appendToLane(
            "src",
            "main",
            HarnessEntryEntity(
                sequence = 0,
                id = "r1",
                sessionId = "src",
                parentId = "u",
                createdAt = 11,
                entryType = SessionTreeStore.RECALL_ENTRY_TYPE,
                customType = "u",
                payloadJson = "recall block",
            ),
        )
        appendMessage(repo, "src", "a", 12, customType = "assistant")

        val rewinder = SessionForkConversationRewinder(sessions, repo, CheckpointStore())
        val newId = checkNotNull(rewinder.forkBranchSession("src", "a", titleOverride = "recall-test"))
        val forked = repo.entries.filter { it.sessionId == newId }
        val newUser = forked.single { it.entryType == "message" && it.customType == "user" }
        val newAssistant = forked.single { it.entryType == "message" && it.customType == "assistant" }
        val newRecall = forked.single { it.entryType == SessionTreeStore.RECALL_ENTRY_TYPE }

        assertEquals("user", newUser.customType)
        assertEquals("assistant", newAssistant.customType)
        assertEquals(newUser.id, newRecall.customType)
    }
}
