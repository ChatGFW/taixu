package top.wkbin.taixu.ui.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.core.model.bot.GroupTodoItem
import top.wkbin.taixu.core.model.bot.GroupToolStep

class OfficeSynergyHelpersTest {
    private val chief = Bot("chief", "统帅", "总管", "p", "s1", sessionId = "s-c", isMainBot = true, createdAt = 1, updatedAt = 1)
    private val coder = Bot("coder", "程序员", "研发", "p", "s2", sessionId = "s-d", isMainBot = false, createdAt = 1, updatedAt = 1)
    private val members = listOf(chief, coder)

    @Test
    fun `merges open and completed group todos onto pixel office board columns`() {
        val todos = listOf(
            GroupTodoItem("t1", "grp1", "对齐接口 Schema", done = false, assigneeBotId = "coder", createdByBotId = "chief", createdAt = 1_000L, updatedAt = 1_000L),
            GroupTodoItem("t2", "grp1", "初始化数据库迁移", done = true, assigneeBotId = "chief", createdByBotId = "chief", createdAt = 1_000L, updatedAt = 3_000L),
        )
        val board = buildOfficeBoardTasks(emptyList(), todos, members, now = 5_000L)
        assertEquals(2, board.size)
        val openCard = board.single { it.id == "todo:t1" }
        assertEquals(OfficeBoardColumn.TODO, openCard.column)
        assertEquals("coder", openCard.botId)
        assertEquals("程序员", openCard.owner)

        val doneCard = board.single { it.id == "todo:t2" }
        assertEquals(OfficeBoardColumn.DONE, doneCard.column)
        assertEquals("chief", doneCard.botId)
    }

    @Test
    fun `extracts sticky note courier handoff from recent note-bot tool step`() {
        val msg = GroupMessage(
            id = "m1",
            groupId = "grp1",
            senderId = "chief",
            senderName = "统帅",
            senderType = GroupSenderType.BOT,
            content = "已同步接口备注",
            timestamp = 9_000L,
            isStreaming = false,
            steps = listOf(
                GroupToolStep(
                    id = "step1",
                    name = "note-bot",
                    success = true,
                    detail = "bot_name=程序员, note=接口已切到 v2",
                ),
            ),
        )
        val handoffs = extractNoteHandoffs(listOf(msg), members, now = 10_000L)
        assertEquals(1, handoffs.size)
        val handoff = handoffs.single()
        assertEquals("chief", handoff.fromBotId)
        assertEquals("coder", handoff.toBotId)
        assertTrue(handoff.stickyNote)
    }

    @Test
    fun `golden key mood renders non-empty pixel sprite when bot awaits secret`() {
        val pixels = PixelOfficeMood.cells(
            state = BotAvatarState.IDLE,
            frame = 0,
            waiting = false,
            yawn = false,
            needsSecret = true,
        )
        assertTrue(pixels.any { it != 0 })
    }
}
