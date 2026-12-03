package top.wkbin.taixu.harness.bot

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import top.wkbin.taixu.core.database.repository.RoomGroupTodoRepository
import top.wkbin.taixu.core.database.repository.RoomPersonaBotRepository
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.bot.memory.BotMemoryReviewService
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator
import top.wkbin.taixu.harness.plugins.HarnessPluginRegistry
import top.wkbin.taixu.harness.plugins.PluginToolRequest
import top.wkbin.taixu.harness.plugins.botManagementPlugin
import top.wkbin.taixu.harness.plugins.botMemoryPlugin
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.rootfs.RootfsValidator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DsBotAlignmentFeaturesTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>().also {
        it.applicationInfo.nativeLibraryDir = it.cacheDir.absolutePath
    }
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val pathManager = RuntimePathManager(context, RootfsValidator(ElfInspector()))
    private val logger = AppLogger(context) { it }
    private val bots = RoomPersonaBotRepository(db.personaBotDao(), db.botGroupSessionDao())
    private val groups = RoomGroupChatRepository(db.groupChatDao(), Json)
    private val todos = RoomGroupTodoRepository(db.groupTodoDao())
    private val assignments = RoomBotAssignmentRepository(db.botAssignmentDao(), Json)
    private val tracker = BotAssignmentTracker(assignments)
    private val memoryManager = BotMemoryManager(pathManager, logger)
    private val scopedMemory = ScopedBotMemoryCoordinator(memoryManager, bots, groups)
    private val residentMemory = BotResidentMemory(memoryManager, scopedMemory, bots)

    @After
    fun tearDown() {
        db.close()
        File(pathManager.baseDir, "bots").deleteRecursively()
    }

    private suspend fun seedTeam() {
        val chief = BotEntity(
            id = "chief",
            name = "统帅",
            role = "总管",
            systemPrompt = "lead",
            avatarSeed = "seed-c",
            modelId = null,
            providerId = null,
            sessionId = "dm-chief",
            isMainBot = true,
            colorHex = "#3D5AFE",
            createdAt = 1,
            updatedAt = 1,
        )
        val coder = chief.copy(id = "coder", name = "程序员", role = "研发", sessionId = "dm-coder", isMainBot = false)
        val secretBot = chief.copy(
            id = "priv01",
            name = "私人账本",
            role = "财务",
            sessionId = "dm-priv",
            isMainBot = false,
            isPrivate = true,
            workspacePath = "/workspace/private-priv01",
        )
        db.personaBotDao().upsert(chief)
        db.personaBotDao().upsert(coder)
        db.personaBotDao().upsert(secretBot)
        memoryManager.initRepo("chief", "统帅")
        memoryManager.initRepo("coder", "程序员")
        memoryManager.initRepo("priv01", "私人账本")
        db.groupChatDao().upsertGroup(GroupChatEntity("grp1", "产品交付群", "chief", "", 1))
        db.groupChatDao().addMember(GroupMemberEntity("grp1", "chief", 0, 1))
        db.groupChatDao().addMember(GroupMemberEntity("grp1", "coder", 1, 1))
        db.botGroupSessionDao().upsert(BotGroupSessionEntity("chief", "grp1", "g-chief", 1))
        db.botGroupSessionDao().upsert(BotGroupSessionEntity("coder", "grp1", "g-coder", 1))
    }

    @Test
    fun `private bot folder and visibility are strictly isolated from peers`() = runBlocking {
        seedTeam()
        val blockedForeignRead = BotPrivacyPolicy.checkToolAccess(
            "dm-coder",
            ToolCall("tc1", 1L, HarnessTool.READ, JsonObject(mapOf("path" to JsonPrimitive("/workspace/private-priv01/ledger.md")))),
            bots,
        )
        assertNotNull(blockedForeignRead)

        val allowedSelfWrite = BotPrivacyPolicy.checkToolAccess(
            "dm-priv",
            ToolCall("tc2", 1L, HarnessTool.WRITE, JsonObject(mapOf("path" to JsonPrimitive("/workspace/private-priv01/ledger.md")))),
            bots,
        )
        assertNull(allowedSelfWrite)

        val blockedOutboundWrite = BotPrivacyPolicy.checkToolAccess(
            "dm-priv",
            ToolCall("tc3", 1L, HarnessTool.WRITE, JsonObject(mapOf("path" to JsonPrimitive("/workspace/shared/leak.txt")))),
            bots,
        )
        assertNotNull(blockedOutboundWrite)
    }

    @Test
    fun `ordinary bots hide main admin tools on inspect and group todo plus note-bot work end to end`() = runBlocking {
        seedTeam()
        val plugin = botManagementPlugin(
            botRepository = bots,
            groupRepository = groups,
            orchestrator = { error("unexpected orchestrator") },
            dispatcher = { error("unexpected dispatcher") },
            assignments = tracker,
            logger = logger,
            todoRepository = todos,
            memoryManager = memoryManager,
        )
        val registry = HarnessPluginRegistry(listOf(plugin))

        val chiefView = registry.inspect("plugin.taixu.bot-management", "dm-chief").second
        val memberView = registry.inspect("plugin.taixu.bot-management", "dm-coder").second
        assertTrue(chiefView.contains("create-bot:"))
        assertFalse(memberView.contains("create-bot:"))

        // list-bots hides private bots from other bots
        val roster = registry.call(
            "plugin.taixu.bot-management",
            "list-bots",
            PluginToolRequest(JsonObject(emptyMap()), "dm-chief", "/workspace", null),
        )
        assertTrue(roster.first)
        assertTrue(roster.second.contains("程序员"))
        assertFalse(roster.second.contains("私人账本"))

        // note-bot appends non-waking handoff note to peer dialogue_notes.md and refuses private bots
        val noteOk = registry.call(
            "plugin.taixu.bot-management",
            "note-bot",
            PluginToolRequest(
                JsonObject(mapOf("bot_name" to JsonPrimitive("程序员"), "note" to JsonPrimitive("接口已切到 v2"))),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(noteOk.first)
        assertTrue(memoryManager.readMemory("coder", BotMemoryManager.DIALOGUE_NOTES).contains("接口已切到 v2"))

        val notePriv = registry.call(
            "plugin.taixu.bot-management",
            "note-bot",
            PluginToolRequest(
                JsonObject(mapOf("bot_name" to JsonPrimitive("私人账本"), "note" to JsonPrimitive("test"))),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertFalse(notePriv.first)

        // manage-group creates group for chief, refuses private member
        val groupCreated = registry.call(
            "plugin.taixu.bot-management",
            "manage-group",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "action" to JsonPrimitive("create"),
                        "name" to JsonPrimitive("架构组"),
                        "member_names" to JsonArray(listOf(JsonPrimitive("程序员"))),
                    ),
                ),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(groupCreated.first)

        // group-todo lifecycle
        val added = registry.call(
            "plugin.taixu.bot-management",
            "group-todo",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "action" to JsonPrimitive("add"),
                        "group_id" to JsonPrimitive("grp1"),
                        "title" to JsonPrimitive("完成数据库迁移校验"),
                        "assignee_bot_name" to JsonPrimitive("程序员"),
                    ),
                ),
                "g-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(added.first)
        val items = todos.listForGroup("grp1")
        assertEquals(1, items.size)
        val markedDone = registry.call(
            "plugin.taixu.bot-management",
            "group-todo",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "action" to JsonPrimitive("done"),
                        "group_id" to JsonPrimitive("grp1"),
                        "todo_id" to JsonPrimitive(items.single().id),
                    ),
                ),
                "g-coder",
                "/workspace",
                null,
            ),
        )
        assertTrue(markedDone.first)
        assertTrue(todos.listForGroup("grp1").single().done)

        // Chief DM receives collaboration SOP context
        val chiefGuide = plugin.contexts.single { it.id == "bot-collaboration-guide" }
            .provide(top.wkbin.taixu.harness.plugins.PluginContextRequest("dm-chief", "/workspace"))
        assertTrue(chiefGuide.contains("统帅"))
        assertTrue(chiefGuide.contains("request-secret"))
    }

    @Test
    fun `secret masking covers long values everywhere and short pins on word boundaries`() {
        val entries = listOf(
            "GITHUB_TOKEN" to "ghp_1234567890abcdefghij",
            "DOOR_PIN" to "4829",
        )
        val raw = "token=ghp_1234567890abcdefghij port=148290 pin=4829!"
        val masked = BotSecretEnvironmentResolver.maskWithEntries(raw, entries)
        assertEquals("token=[secret:GITHUB_TOKEN] port=148290 pin=[secret:DOOR_PIN]!", masked)
    }

    @Test
    fun `three-scope memory isolates group and team scopes and auto-review extracts durable preferences`() = runBlocking {
        seedTeam()
        val memPlugin = botMemoryPlugin(bots, memoryManager, residentMemory, scopedMemory)
        val registry = HarnessPluginRegistry(listOf(memPlugin))

        // Chief writes team memory; member writes group memory
        val teamWrite = registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "scope" to JsonPrimitive("team"),
                        "path" to JsonPrimitive("MEMORY.md"),
                        "content" to JsonPrimitive("- 全仓单文件严禁超过 400 行"),
                    ),
                ),
                "dm-chief",
                "/workspace",
                null,
            ),
        )
        assertTrue(teamWrite.first)

        val groupWrite = registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "scope" to JsonPrimitive("group"),
                        "group_id" to JsonPrimitive("grp1"),
                        "path" to JsonPrimitive("MEMORY.md"),
                        "content" to JsonPrimitive("- 本群统一使用 Miuix 组件"),
                    ),
                ),
                "g-coder",
                "/workspace",
                null,
            ),
        )
        assertTrue(groupWrite.first)

        // Secret literal in memory-write is rejected
        val secretWrite = registry.call(
            "plugin.taixu.bot-memory",
            "memory-write",
            PluginToolRequest(
                JsonObject(
                    mapOf(
                        "path" to JsonPrimitive("preferences.md"),
                        "content" to JsonPrimitive("key is sk-abcdefghijklmnopqrstuvwxyz123456"),
                    ),
                ),
                "dm-coder",
                "/workspace",
                null,
            ),
        )
        assertFalse(secretWrite.first)

        // Frozen resident memory in group session includes team + group, while private bot gets neither
        val groupRendered = residentMemory.render("coder", "g-coder")
        assertTrue(groupRendered.contains("全仓单文件严禁超过 400 行"))
        assertTrue(groupRendered.contains("本群统一使用 Miuix 组件"))

        val privRendered = residentMemory.render("priv01", "dm-priv")
        assertFalse(privRendered.contains("全仓单文件严禁超过 400 行"))
        assertFalse(privRendered.contains("本群统一使用 Miuix 组件"))

        // Post-turn Memory Review via fake pure-chat judge caller
        val fakeModel = ModelConfig(
            name = "Fake",
            provider = "openai",
            model = "fake-model",
            baseUrl = "http://127.0.0.1:9",
            apiKey = "fake",
        )
        val reviewService = BotMemoryReviewService(
            memoryManager = memoryManager,
            scopedCoordinator = scopedMemory,
            caller = { _, _ -> """{"entries":["默认提交信息使用中文 conventional commits"]}""" },
            modelResolver = { _, _ -> fakeModel },
            logger = logger,
        )
        val coderBot = bots.getBot("coder")!!
        val addedCount = reviewService.reviewBotTurn(
            bot = coderBot,
            userText = "以后提交信息统一用中文 conventional commits",
            assistantReply = "好的，已记住该偏好。",
        )
        assertEquals(1, addedCount)
        assertTrue(memoryManager.readMemory("coder", BotMemoryManager.PREFERENCES).contains("中文 conventional commits"))
    }
}
