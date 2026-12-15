package top.wkbin.taixu.ui.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.groupchat.AttachmentPromptText

class BotDirectChatProjectionTest {
    private val chief = Bot(
        id = "chief",
        name = "统帅",
        role = "团队总管",
        systemPrompt = "lead",
        avatarSeed = "seed",
        sessionId = "dm-chief",
        isMainBot = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun `projects user message and multi-step assistant turn with reasoning and tool steps`() {
        val raw = listOf(
            UserMessage(id = "u1", createdAt = 10L, text = "帮我建一个开发群"),
            ToolCall(
                id = "tc1",
                createdAt = 20L,
                tool = HarnessTool.READ,
                reasoning = "先调用 manage-group 创建群聊",
                rawToolName = "manage-group",
            ),
            ToolResult(
                id = "tr1",
                createdAt = 30L,
                toolCallId = "tc1",
                success = true,
                output = "已创建群聊 研发群",
                durationMs = 42L,
            ),
            AssistantText(
                id = "a1",
                createdAt = 40L,
                text = "研发群已建好，需要我继续孵化成员吗？",
                reasoning = "群聊已就绪，向用户确认下一步",
            ),
        )

        val projected = projectBotDirectMessages(chief, raw, sessionActive = false)
        assertEquals(2, projected.size)

        val userBubble = projected[0]
        assertEquals(GroupSenderType.USER, userBubble.senderType)
        assertEquals("帮我建一个开发群", userBubble.content)

        val botBubble = projected[1]
        assertEquals(GroupSenderType.BOT, botBubble.senderType)
        assertFalse(botBubble.isStreaming)
        assertEquals("研发群已建好，需要我继续孵化成员吗？", botBubble.content)
        assertTrue(botBubble.reasoning.contains("先调用 manage-group 创建群聊"))
        assertEquals(1, botBubble.steps.size)
        assertEquals("manage-group", botBubble.steps.single().name)
        assertEquals(true, botBubble.steps.single().success)
    }

    @Test
    fun `marks only trailing turn as streaming when session is active`() {
        val raw = listOf(
            UserMessage(id = "u1", createdAt = 10L, text = "第一句"),
            AssistantText(id = "a1", createdAt = 20L, text = "第一句回复"),
            UserMessage(id = "u2", createdAt = 30L, text = "第二句"),
            AssistantText(id = "a2", createdAt = 40L, text = "正在生成的第二句…"),
        )
        val projected = projectBotDirectMessages(chief, raw, sessionActive = true)
        assertEquals(4, projected.size)
        assertFalse(projected[1].isStreaming)
        assertTrue(projected[3].isStreaming)
    }

    @Test
    fun `extracts newly created group jump cards from manage-group tool output`() {
        val raw = listOf(
            UserMessage(id = "u1", createdAt = 10L, text = "帮我建一个前后端群"),
            ToolCall(id = "tc1", createdAt = 20L, tool = HarnessTool.READ, rawToolName = "manage-group"),
            ToolResult(
                id = "tr1",
                createdAt = 30L,
                toolCallId = "tc1",
                success = true,
                output = "✅ 已创建群聊「前后端冲刺群」（group_id=grp-7788），成员：统帅、程序员",
            ),
            AssistantText(id = "a1", createdAt = 40L, text = "群聊已创建完成。"),
        )
        val jumps = extractCreatedGroupsByTurn(raw)
        val turnJumps = jumps["turn:tc1"].orEmpty()
        assertEquals(1, turnJumps.size)
        assertEquals("grp-7788", turnJumps.single().groupId)
        assertEquals("前后端冲刺群", turnJumps.single().groupName)
    }

    @Test
    fun `keeps document attachments while trimming mount block from user text`() {
        val raw = listOf(
            UserMessage(
                id = "u1",
                createdAt = 10L,
                text = "看下这份需求\n\n${AttachmentPromptText.MOUNT_HEADER}\n" +
                    "- photo.png：/attachments/s1/0-photo.png\n" +
                    "- 需求.pdf：/attachments/s1/1-需求.pdf",
            ),
        )

        val bubble = projectBotDirectMessages(chief, raw, sessionActive = false).single()

        assertEquals("看下这份需求", bubble.content)
        assertEquals(listOf("需求.pdf"), bubble.attachments.map { it.name })
        assertFalse(bubble.attachments.single().isImageAttachment())
    }
}
