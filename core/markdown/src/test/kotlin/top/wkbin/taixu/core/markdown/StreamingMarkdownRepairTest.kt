package top.wkbin.taixu.core.markdown

import org.junit.Assert.assertEquals
import org.junit.Test
import top.wkbin.taixu.core.model.ChunkedText

class StreamingMarkdownRepairTest {
    @Test fun `closes unclosed inline emphasis code and suppresses dangling openers`() {
        assertEquals("**加粗文本**", repairStreamingMarkdown("**加粗文本"))
        assertEquals("*italic*", repairStreamingMarkdown("*italic"))
        assertEquals("~~删除线~~", repairStreamingMarkdown("~~删除线"))
        assertEquals("请看 `inline code`", repairStreamingMarkdown("请看 `inline code"))
        assertEquals("正文", repairStreamingMarkdown("正文 **"))
        assertEquals("**bold**", repairStreamingMarkdown("**bold *"))
        assertEquals("你好", repairStreamingMarkdown("你好 `"))
    }

    @Test fun `preserves cjk emphasis and keeps snake_case and math untouched`() {
        assertEquals("**「重点」**内容", repairStreamingMarkdown("**「重点」**内容"))
        assertEquals("variable_name_here", repairStreamingMarkdown("variable_name_here"))
        assertEquals("\$\$\\sum_{i=1}^n a_i * b_i\$\$", repairStreamingMarkdown("\$\$\\sum_{i=1}^n a_i * b_i\$\$"))
        assertEquals("\$\$x * y", repairStreamingMarkdown("\$\$x * y"))
    }

    @Test fun `handles partial links images and html tags without raw flicker`() {
        assertEquals("请访问 官方文档", repairStreamingMarkdown("请访问 [官方文档](https://example.com/docs"))
        assertEquals("**请访问 官方文档**", repairStreamingMarkdown("**请访问 [官方文档](https://example.com"))
        assertEquals("先看说明", repairStreamingMarkdown("先看说明 ![预览图](https://a.test/pic"))
        assertEquals("先看说明", repairStreamingMarkdown("先看说明 ![预览"))
        assertEquals("正文", repairStreamingMarkdown("正文 <span class=\"muted"))
        assertEquals("保留 `<tag`", repairStreamingMarkdown("保留 `<tag`"))
    }

    @Test fun `holds back incomplete fence headers partial markers and unfinished tables`() {
        assertEquals("前面段落", repairStreamingMarkdown("前面段落\n\n```kotl"))
        assertEquals("前面段落\n\n```kotlin\nval **raw = 1", repairStreamingMarkdown("前面段落\n\n```kotlin\nval **raw = 1"))
        assertEquals("已确认", repairStreamingMarkdown("已确认\n###"))
        assertEquals("第一项", repairStreamingMarkdown("第一项\n1."))
        assertEquals("引文", repairStreamingMarkdown("引文\n\n| A | B |\n| --- | --"))
        val readyTable = "引文\n\n| A | B |\n| --- | --- |\n| 1 | 2"
        assertEquals(readyTable, repairStreamingMarkdown(readyTable))
    }

    @Test fun `incremental repair matches stateless repair and final block tree stays intact`() {
        val full = """
            # 标题

            包含 **加粗**、`code` 和 [链接](https://example.com) 的段落。

            | 列1 | 列2 |
            | --- | --- |
            | 值1 | 值2 |
        """.trimIndent() + "\n"
        val stateful = StreamingMarkdownRepair()
        var prefix = ""
        for (chunk in full.chunked(3)) {
            prefix += chunk
            assertEquals(repairStreamingMarkdown(prefix), stateful.repair(prefix))
        }
        assertEquals(full, stateful.repair(full))

        val incremental = IncrementalMarkdown { tail ->
            parseMarkdownBlocks(repairStreamingMarkdownTail(tail), cache = false)
        }
        val builder = ChunkedText.Builder()
        full.chunked(4).forEach { builder.append(it); incremental.update(builder.snapshot()) }
        assertEquals(parseMarkdownBlocks(full, cache = false), incremental.update(builder.snapshot()))
    }
}
