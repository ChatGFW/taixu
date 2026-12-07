package top.wkbin.taixu.ui.bot

import org.junit.Assert.assertEquals
import org.junit.Test
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.core.model.bot.GroupToolStep

class BotRichViewCardTest {
    @Test
    fun `extracts and deduplicates rich views from tool step and markdown body`() {
        val block = """
            ```taixu-view
            {"title":"架构对比","kind":"table","columns":["方案","耗时"],"rows":[["A","12ms"],["B","45ms"]],"actions":["采用方案 A"]}
            ```
        """.trimIndent()
        val msg = GroupMessage(
            id = "m1",
            groupId = "g1",
            senderId = "b1",
            senderName = "架构师",
            senderType = GroupSenderType.BOT,
            content = "已完成对比分析：\n$block",
            timestamp = 1_000L,
            steps = listOf(
                GroupToolStep(
                    id = "s1",
                    name = "show-view",
                    success = true,
                    detail = "✅ 已挂载：\n$block",
                ),
            ),
        )
        val extracted = extractBotRichViews(msg)
        assertEquals("已完成对比分析：", extracted.cleanedText)
        assertEquals(1, extracted.views.size)
        assertEquals("架构对比", extracted.views.single().title)
        assertEquals(listOf("方案", "耗时"), extracted.views.single().columns)
        assertEquals(listOf("采用方案 A"), extracted.views.single().actions)
    }
}
