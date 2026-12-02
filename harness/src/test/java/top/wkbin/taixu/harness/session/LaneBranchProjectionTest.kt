package top.wkbin.taixu.harness.session

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.database.AppDatabase
import top.wkbin.taixu.core.database.HarnessBlobStore
import top.wkbin.taixu.core.database.HarnessEntryEntity
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.RoomHarnessRuntimeRepository
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.projection.CurrentSessionTracker
import top.wkbin.taixu.harness.projection.SessionMessageProjector
import android.content.Context
import kotlinx.serialization.json.JsonObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaneBranchProjectionTest {
    @Test
    fun resumedSubagentPreservesTaskTitleAndToolCount() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repository = RoomHarnessRuntimeRepository(database.harnessRuntimeDao())
            val store = SessionTreeStore(repository, Json, AppLogger(context, SensitiveDataRedactor { it }))
            val manager = LaneManager(repository, store)
            val lane = "subagent:research:resume"
            store.append("session", UserMessage("parent", 1L, "父任务"))
            manager.create("session", lane, "parent")
            store.append("session", UserMessage("task", 2L, "【子智能体任务指派】\n任务目标：调查问题"), lane)
            store.append("session", top.wkbin.taixu.harness.ToolCall("read", 3L,
                top.wkbin.taixu.harness.HarnessTool.READ, kotlinx.serialization.json.JsonObject(emptyMap())), lane)
            store.append("session", top.wkbin.taixu.harness.ToolResult("result", 4L, "read", true, "已读取"), lane)
            store.append("session", UserMessage("resume", 5L, "继续"), lane)

            val child = manager.branches("session").single { it.laneName == lane }
            assertEquals("调查问题 · research", child.name)
            assertEquals(1, child.toolCallCount)
            assertEquals(4, child.depth)
            assertEquals(listOf("task", "read", "result", "resume"), manager.subagentTranscript("session", lane).map { it.id })
        } finally {
            database.close()
        }
    }

    @Test
    fun sharedAncestorsPreserveNearestNamedLaneAndBranchPreviews() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repository = RoomHarnessRuntimeRepository(database.harnessRuntimeDao())
            val store = SessionTreeStore(repository, Json, AppLogger(context, SensitiveDataRedactor { it }))
            val manager = LaneManager(repository, store)
            store.append("session", UserMessage("root", 1L, "common context"))
            manager.create("session", "branch:outer:outer", "root")
            store.append("session", AssistantText("middle", 2L, "shared reply"), "branch:outer:outer")
            manager.create("session", "branch:inner:inner", "middle")
            store.append("session", AssistantText("inner-leaf", 3L, "inner preview"), "branch:inner:inner")
            manager.create("session", "subagent:research:one", "middle")
            store.append("session", UserMessage("task", 4L, "任务目标：调查问题"), "subagent:research:one")
            store.append("session", AssistantText("child-leaf", 5L, "child preview"), "subagent:research:one")

            val branches = manager.branches("session")
            assertTrue(branches.first().isCurrent)
            val inner = branches.single { it.leafId == "inner-leaf" }
            assertEquals("branch:inner:inner", inner.laneName)
            assertEquals("inner preview", inner.preview)
            assertEquals(3, inner.depth)
            val child = branches.single { it.leafId == "child-leaf" }
            assertEquals(ConversationBranchKind.SUBAGENT, child.kind)
            assertEquals("调查问题 · research", child.name)
            assertEquals("child preview", child.preview)
            assertEquals(2, child.depth)
        } finally {
            database.close()
        }
    }

    @Test
    fun branchesAndSubagentTranscriptSkipFullEntryPayloadsAndParentBlobs() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val blobStore = HarnessBlobStore(context)
        try {
            val roomRepo = RoomHarnessRuntimeRepository(database.harnessRuntimeDao(), blobStore)
            val repository = object : HarnessRuntimeRepository by roomRepo {
                override suspend fun listEntries(sessionId: String): List<HarnessEntryEntity> {
                    error("listEntries must not be called by lightweight branch projection")
                }
            }
            val store = SessionTreeStore(repository, Json, AppLogger(context, SensitiveDataRedactor { it }))
            val manager = LaneManager(repository, store)

            store.append("s-heavy", UserMessage("u1", 1L, "主任务"))
            store.append("s-heavy", ToolCall("c1", 2L, HarnessTool.READ, JsonObject(emptyMap())))
            store.append("s-heavy", ToolResult("r1", 3L, "c1", true, "X".repeat(64 * 1024)))
            store.append("s-heavy", AssistantText("a1", 4L, "父会话最新结论"))

            val subLane = "subagent:research:isolated"
            manager.create("s-heavy", subLane, "a1")
            store.append("s-heavy", UserMessage("sub-u1", 5L, "【子智能体任务指派】\n任务目标：轻量排查"), subLane)
            store.append("s-heavy", AssistantText("sub-a1", 6L, "子任务结论"), subLane)

            val branches = manager.branches("s-heavy")
            val main = branches.single { it.kind == ConversationBranchKind.MAIN }
            assertEquals("父会话最新结论", main.preview)
            assertEquals(1, main.toolCallCount)

            val child = branches.single { it.laneName == subLane }
            assertEquals("轻量排查 · research", child.name)
            assertEquals("子任务结论", child.preview)
            assertEquals(listOf("sub-u1", "sub-a1"), manager.subagentTranscript("s-heavy", subLane).map { it.id })
        } finally {
            blobStore.deleteSessionBlobs("s-heavy")
            database.close()
        }
    }

    @Test
    fun decodePropagatesOutOfMemoryErrorWithoutRecordingFalseCorruption() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repository = RoomHarnessRuntimeRepository(database.harnessRuntimeDao())
            val oomMigrations = SessionPayloadMigrations(
                listOf(PayloadMigrationStep(0, 1) { throw OutOfMemoryError("simulated heap exhaustion") }),
            )
            val store = SessionTreeStore(
                repository = repository,
                json = Json,
                logger = AppLogger(context, SensitiveDataRedactor { it }),
                payloadMigrations = oomMigrations,
            )
            val entity = HarnessEntryEntity(
                id = "e-oom",
                sessionId = "s-oom",
                parentId = null,
                createdAt = 1L,
                entryType = "message",
                customType = "user",
                payloadJson = "{}",
                payloadVersion = 0,
            )
            try {
                store.decode(entity)
                fail("Expected OutOfMemoryError to propagate")
            } catch (_: OutOfMemoryError) {
            }
            assertTrue(store.corruptionReport("s-oom").isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun trimMemoryEvictsBackgroundSessionFlowsWhileKeepingForeground() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val repository = RoomHarnessRuntimeRepository(database.harnessRuntimeDao())
            val store = SessionTreeStore(repository, Json, AppLogger(context, SensitiveDataRedactor { it }))
            val tracker = CurrentSessionTracker().apply { select("fg") }
            val projector = SessionMessageProjector(store, tracker)
            projector.replaceAll("fg", listOf(UserMessage("m1", 1L, "前台消息")))
            projector.replaceAll("bg", listOf(UserMessage("m2", 2L, "后台缓存消息")))
            assertEquals(1, projector.snapshot("bg").size)

            projector.trimMemory()

            assertEquals(1, projector.snapshot("fg").size)
            assertFalse(projector.snapshot("bg").any { it.id == "m2" })
        } finally {
            database.close()
        }
    }
}
