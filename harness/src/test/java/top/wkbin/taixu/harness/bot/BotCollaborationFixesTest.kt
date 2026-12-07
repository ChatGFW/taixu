package top.wkbin.taixu.harness.bot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.database.AppDatabase
import top.wkbin.taixu.core.database.BotEntity
import top.wkbin.taixu.core.database.BotGroupSessionEntity
import top.wkbin.taixu.core.database.GroupChatEntity
import top.wkbin.taixu.core.database.GroupMemberEntity
import top.wkbin.taixu.core.database.RoomBotAssignmentRepository
import top.wkbin.taixu.core.database.repository.RoomGroupChatRepository
import top.wkbin.taixu.core.database.repository.RoomPersonaBotRepository
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAssignmentStatus
import top.wkbin.taixu.core.model.bot.GroupRound
import top.wkbin.taixu.core.model.bot.GroupRoundSlot
import top.wkbin.taixu.core.model.bot.GroupRoundStatus
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator
import top.wkbin.taixu.harness.groupchat.GroupReplyQueue
import top.wkbin.taixu.harness.groupchat.GroupRoundCoordinator
import top.wkbin.taixu.harness.groupchat.GroupTurnOutcome
import top.wkbin.taixu.harness.plugins.HarnessPluginRegistry
import top.wkbin.taixu.harness.plugins.PluginToolRequest
import top.wkbin.taixu.harness.plugins.botManagementPlugin
import top.wkbin.taixu.harness.plugins.botMemoryPlugin
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.rootfs.RootfsValidator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BotCollaborationFixesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>().also {
        it.applicationInfo.nativeLibraryDir = it.cacheDir.absolutePath
    }
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val pathManager = RuntimePathManager(context, RootfsValidator(ElfInspector()))
    private val logger = AppLogger(context) { it }
    private val bots = RoomPersonaBotRepository(db.personaBotDao(), db.botGroupSessionDao())
    private val groups = RoomGroupChatRepository(db.groupChatDao(), Json)
    private val assignmentRepo = RoomBotAssignmentRepository(db.botAssignmentDao(), Json)
    private val tracker = BotAssignmentTracker(assignmentRepo)
    private val memoryManager = BotMemoryManager(pathManager, logger)
    private val scopedMemory = ScopedBotMemoryCoordinator(memoryManager, bots, groups)
    private val residentMemory = BotResidentMemory(memoryManager, scopedMemory, bots)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        File(pathManager.baseDir, "bots").deleteRecursively()
    }

    private suspend fun seedPeers() {
        val chief = BotEntity("chief", "统帅", "总管", "lead", "s1", null, null, "dm-chief", true, "#3D5AFE", 1, 1)
        val peerA = chief.copy(id = "peerA", name = "Alice", role = "前端", sessionId = "dm-a", isMainBot = false)
        val peerB = chief.copy(id = "peerB", name = "Bob", role = "后端", sessionId = "dm-b", isMainBot = false)
        db.personaBotDao().upsert(chief)
        db.personaBotDao().upsert(peerA)
        db.personaBotDao().upsert(peerB)
        memoryManager.initRepo("chief", "统帅")
        memoryManager.initRepo("peerA", "Alice")
        memoryManager.initRepo("peerB", "Bob")
        memoryManager.writeMemory("peerB", BotMemoryManager.PERSONA, "Bob 公开人格", "init")
        memoryManager.writeMemory("peerB", BotMemoryManager.PREFERENCES, "Bob 私有偏好", "init")
        db.groupChatDao().upsertGroup(GroupChatEntity("grp1", "研发群", "chief", "", 1))
        db.groupChatDao().addMember(GroupMemberEntity("grp1", "chief", 0, 1))
        db.groupChatDao().addMember(GroupMemberEntity("grp1", "peerA", 1, 1))
        db.groupChatDao().addMember(GroupMemberEntity("grp1", "peerB", 2, 1))
        db.botGroupSessionDao().upsert(BotGroupSessionEntity("chief", "grp1", "g-chief", 1))
        db.botGroupSessionDao().upsert(BotGroupSessionEntity("peerA", "grp1", "g-a", 1))
        db.botGroupSessionDao().upsert(BotGroupSessionEntity("peerB", "grp1", "g-b", 1))
    }

    @Test
    fun `cross bot read allows only persona for non-main callers while main bot can read peer files`() = runBlocking {
        seedPeers()
        val alice = bots.getBot("peerA")!!
        val chief = bots.getBot("chief")!!

        assertEquals(
            "Bob 公开人格",
            scopedMemory.readScoped(alice, "dm-a", "own", "persona.md", targetBotName = "Bob").trim(),
        )
        assertTrue(
            runCatching {
                scopedMemory.readScoped(alice, "dm-a", "own", "preferences.md", targetBotName = "Bob")
            }.isFailure,
        )
        assertEquals(
            "Bob 私有偏好",
            scopedMemory.readScoped(chief, "dm-chief", "own", "preferences.md", targetBotName = "Bob").trim(),
        )
    }

    @Test
    fun `memory write to group, team, or persona invalidates resident memory cache`() = runBlocking {
        seedPeers()
        val memPlugin = botMemoryPlugin(bots, memoryManager, residentMemory, scopedMemory)
        val registry = HarnessPluginRegistry(listOf(memPlugin))

        scopedMemory.writeScoped(bots.getBot("chief")!!, "dm-chief", "team", "MEMORY.md", "team-v1", "v1")
        scopedMemory.writeScoped(bots.getBot("peerA")!!, "g-a", "group", "MEMORY.md", "group-v1", "v1", "grp1")
        val initial = residentMemory.render("peerB", "g-b")
        assertTrue(initial.contains("team-v1"))
        assertTrue(initial.contains("group-v1"))
        assertTrue(initial.contains("Bob 公开人格"))

        // 更新 group/MEMORY.md -> 刷新本群快照
        registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(mapOf("scope" to JsonPrimitive("group"), "group_id" to JsonPrimitive("grp1"), "path" to JsonPrimitive("MEMORY.md"), "content" to JsonPrimitive("group-v2"))),
                "g-a",
                "/workspace",
                null,
            ),
        )
        assertTrue(residentMemory.render("peerB", "g-b").contains("group-v2"))

        // 更新 team/MEMORY.md -> 刷新团队快照
        registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(mapOf("scope" to JsonPrimitive("team"), "path" to JsonPrimitive("MEMORY.md"), "content" to JsonPrimitive("team-v2"))),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(residentMemory.render("peerB", "g-b").contains("team-v2"))

        // 主控代更成员 persona.md -> 刷新该成员快照
        registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(mapOf("scope" to JsonPrimitive("own"), "target_bot_name" to JsonPrimitive("Bob"), "path" to JsonPrimitive("persona.md"), "content" to JsonPrimitive("Bob 新人格 v2"))),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(residentMemory.render("peerB", "g-b").contains("Bob 新人格 v2"))
    }

    @Test
    fun `manage-group blocks removing group admin and assign-task matches trimmed case-insensitive bot_name`() = runBlocking {
        seedPeers()
        var dispatchedBotId: String? = null
        val plugin = botManagementPlugin(
            botRepository = bots,
            groupRepository = groups,
            orchestrator = {
                throw UnsupportedOperationException("orchestrator stub not needed before dispatch")
            },
            dispatcher = { error("unused") },
            assignments = tracker,
            logger = logger,
        )
        val registry = HarnessPluginRegistry(listOf(plugin))

        val removeAdmin = registry.call(
            "plugin.taixu.bot-management",
            "manage-group",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "action" to JsonPrimitive("remove_member"),
                        "group_id" to JsonPrimitive("grp1"),
                        "bot_name" to JsonPrimitive("统帅"),
                    ),
                ),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertFalse(removeAdmin.first)
        assertTrue(removeAdmin.second.contains("管理员"))

        // 验证带空格与不同大小写的 bot_name 在群聊派发时能匹配到 Alice（因未初始化 runtime 返回执行器未初始化，而非找不到 Bot）
        val assignTrimmed = registry.call(
            "plugin.taixu.bot-management",
            "assign-task",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "bot_name" to JsonPrimitive("  alice  "),
                        "group_id" to JsonPrimitive("grp1"),
                        "task" to JsonPrimitive("检查组件"),
                    ),
                ),
                "g-chief",
                "/workspace",
                null,
            ),
        )
        assertFalse(assignTrimmed.first)
        assertTrue("应通过名称匹配进入执行器检查，实际为: ${assignTrimmed.second}", assignTrimmed.second.contains("执行器"))
        assertEquals(null, dispatchedBotId)
    }

    @Test
    fun `assignment tracker cancels deep delegation chain up to 8 levels and empty group round finishes cancelled`() = runBlocking {
        seedPeers()
        val jobs = (1..8).map { Job() }
        var parentId: String? = null
        for (depth in 1..8) {
            val id = "task-d$depth"
            val item = BotAssignment(
                id = id,
                groupId = "grp1",
                botId = "peerA",
                botName = "Alice",
                title = "d$depth",
                task = "work",
                status = BotAssignmentStatus.RUNNING,
                createdAt = depth.toLong(),
                startedAt = depth.toLong(),
                parentAssignmentId = parentId,
            )
            tracker.start(item, jobs[depth - 1])
            parentId = id
        }
        tracker.cancel("task-d1")
        assertTrue("8 层委派链 Job 应全部取消", jobs.all { it.isCancelled })
        assertTrue(tracker.active.value.isEmpty())

        // 空成员群聊恢复/运行轮次时不得残留 RUNNING，应标记为 CANCELLED
        db.groupChatDao().upsertGroup(GroupChatEntity("empty-grp", "空群", "chief", "", 1))
        val now = System.currentTimeMillis()
        groups.insertRound(
            GroupRound(
                id = "orphan-round",
                groupId = "empty-grp",
                trigger = "hi",
                slots = listOf(GroupRoundSlot("peerA", "Alice")),
                status = GroupRoundStatus.RUNNING,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val coordinator = GroupRoundCoordinator(
            groups = groups,
            queue = GroupReplyQueue(scope),
            responder = { _, _, _, _, _, _, _, _, _ -> GroupTurnOutcome("unused", failed = false) },
            scope = scope,
            logger = logger,
        )
        coordinator.recover()
        withTimeout(5_000) {
            while (groups.findRound("orphan-round")?.status != GroupRoundStatus.CANCELLED) delay(10)
        }
        assertEquals(GroupRoundStatus.CANCELLED, groups.findRound("orphan-round")?.status)
    }
}
