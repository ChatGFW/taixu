package top.wkbin.taixu.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderClientThinkTagTest {

    @Test
    fun `extractThinkTags separates reasoning from content properly`() {
        val rawContent = "<think>让我先仔细分析一下任务需求</think>这是最终的回复内容。"
        val (content, reasoning) = ProviderClient.extractThinkTags(rawContent, null)
        assertEquals("这是最终的回复内容。", content)
        assertEquals("让我先仔细分析一下任务需求", reasoning)
    }

    @Test
    fun `extractThinkTags handles unclosed think tag gracefully`() {
        val rawContent = "<think>未完成的思考"
        val (content, reasoning) = ProviderClient.extractThinkTags(rawContent, null)
        assertNull(content)
        assertEquals("未完成的思考", reasoning)
    }

    @Test
    fun `stripThinkTags cleanly removes think tags and contents`() {
        val raw = "<think>思考过程 123</think>实际文本"
        val stripped = ProviderClient.stripThinkTags(raw)
        assertEquals("实际文本", stripped)
    }

    @Test
    fun `ThinkTagStreamDemuxer demuxes stream chunks seamlessly across tag boundaries`() {
        val deltas = mutableListOf<String>()
        val reasonings = mutableListOf<String>()
        val demuxer = ThinkTagStreamDemuxer(
            onReasoning = { reasonings.add(it) },
            onDelta = { deltas.add(it) },
        )

        // 模拟跨 chunk 的 <think> 标签分片
        demuxer.onContentChunk("<th")
        demuxer.onContentChunk("ink>深度")
        demuxer.onContentChunk("思考中...")
        demuxer.onContentChunk("</th")
        demuxer.onContentChunk("ink>正文")
        demuxer.onContentChunk("开始。")
        demuxer.flush()

        assertEquals("深度思考中...", demuxer.fullReasoning.toString())
        assertEquals("正文开始。", demuxer.fullText.toString())
        assertEquals("正文开始。", deltas.joinToString(""))
    }

    @Test
    fun `ThinkTagStreamDemuxer breaks reasoning repetition loop`() {
        val reasonings = mutableListOf<String>()
        val demuxer = ThinkTagStreamDemuxer(
            onReasoning = { reasonings.add(it) },
            onDelta = { },
        )

        // 产生 200 字符以上前缀
        demuxer.onExplicitReasoningChunk("开始思考...".repeat(30))
        val repeatedPhrase = "让我们重新审视一下这个问题。"
        // 重复发送同一个 15 字符的短语 10 次
        repeat(10) {
            demuxer.onExplicitReasoningChunk(repeatedPhrase)
        }

        assertTrue(demuxer.fullReasoning.contains("思维链重复自旋死循环"))
    }

    @Test
    fun `stripThinkTags and extractThinkTags preserve literal think tags inside inline and fenced code`() {
        val inlineSample = "解析器遇到 `<think>` 标签时会分流，后面的正文必须完整保留。"
        assertEquals(inlineSample, ProviderClient.stripThinkTags(inlineSample))
        assertEquals(Pair(inlineSample, null), ProviderClient.extractThinkTags(inlineSample, null))

        val fencedSample = "代码如下：\n```kotlin\nval raw = \"<think>示例</think>\"\nval open = \"<think>\"\n```\n以上是完整说明。"
        assertEquals(fencedSample, ProviderClient.stripThinkTags(fencedSample))
        assertEquals(Pair(fencedSample, null), ProviderClient.extractThinkTags(fencedSample, null))

        val mixedSample = "<think>先分析 `<think>` 误判原因</think>\n请保留行内 `<think>` 字面量。"
        val (content, reasoning) = ProviderClient.extractThinkTags(mixedSample, null)
        assertEquals("请保留行内 `<think>` 字面量。", content)
        assertEquals("先分析 `<think>` 误判原因", reasoning)
    }

    @Test
    fun `ThinkTagStreamDemuxer ignores think tags inside inline backticks and code fences across chunks`() {
        val deltas = StringBuilder()
        val reasonings = StringBuilder()
        val demuxer = ThinkTagStreamDemuxer(
            onReasoning = { reasonings.append(it) },
            onDelta = { deltas.append(it) },
        )

        demuxer.onContentChunk("<th")
        demuxer.onContentChunk("ink>真实思考</think>讨论 `<th")
        demuxer.onContentChunk("ink>` 与\n``")
        demuxer.onContentChunk("`xml\n<th")
        demuxer.onContentChunk("ink>代码块内</think>\n```\n结尾")
        demuxer.flush()

        assertEquals("真实思考", reasonings.toString())
        assertEquals("讨论 `<think>` 与\n```xml\n<think>代码块内</think>\n```\n结尾", deltas.toString())
    }
}
