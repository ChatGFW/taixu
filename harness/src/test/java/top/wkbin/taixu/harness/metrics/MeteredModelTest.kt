package top.wkbin.taixu.harness.metrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.ChatUsage
import top.wkbin.taixu.harness.LlmApiAdapter
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.core.LlmApi

class MeteredModelTest {

    private class FakeAdapter(
        override val api: LlmApi = LlmApi.OPENAI_COMPLETIONS,
        private val chatBehavior: suspend () -> ChatResult = {
            ChatResult(
                content = "ok",
                toolCalls = emptyList(),
                usage = ChatUsage(inputTokens = 100, outputTokens = 25, cacheReadTokens = 40, cacheWriteTokens = 10),
            )
        },
        private val streamBehavior: suspend ((String) -> Unit) -> ChatResult = { onDelta ->
            onDelta("hi")
            ChatResult(
                content = "hi",
                toolCalls = emptyList(),
                usage = ChatUsage(inputTokens = 50, outputTokens = 12, cacheReadTokens = 20),
            )
        },
    ) : LlmApiAdapter {
        override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult = chatBehavior()

        override suspend fun chatStream(
            model: ModelConfig,
            messages: List<ApiMessage>,
            onReasoning: (String) -> Unit,
            onToolProgress: (ToolCallStreamProgress) -> Unit,
            onDelta: (String) -> Unit,
        ): ChatResult = streamBehavior(onDelta)
    }

    private fun testModel() = ModelConfig(
        name = "Test Model",
        provider = "openai",
        model = "gpt-4o-mini",
        baseUrl = "https://api.example.com/v1",
        apiKey = "test-key",
    )

    @Test
    fun `metered adapter records chat and chatStream usage into tally and ledger`() = runBlocking {
        var clockMs = 1_000L
        val ledger = InMemoryModelUsageLedger(maxEntries = 10)
        val adapter = MeteredLlmApiAdapter(
            inner = FakeAdapter(),
            sink = ledger,
            sessionKey = "sess-m1",
            clock = {
                val now = clockMs
                clockMs += 50L
                now
            },
        )
        val tally = RunUsageTally()
        val deltas = mutableListOf<String>()

        withContext(tally + UsagePurposeContext(UsagePurpose.SUBAGENT)) {
            val r1 = adapter.chat(testModel(), emptyList())
            assertEquals("ok", r1.content)
            val r2 = adapter.chatStream(testModel(), emptyList()) { deltas += it }
            assertEquals("hi", r2.content)
        }

        assertEquals(listOf("hi"), deltas)
        val snap = tally.snapshot()
        assertEquals(2, snap.calls)
        assertEquals(0, snap.failedCalls)
        assertEquals(2, snap.httpAttempts)
        assertEquals(150L, snap.inputTokens)
        assertEquals(37L, snap.outputTokens)
        assertEquals(60L, snap.cacheReadTokens)
        assertEquals(10L, snap.cacheWriteTokens)
        assertEquals(100L, snap.totalDurationMs)

        val records = ledger.recentRecords()
        assertEquals(2, records.size)
        assertEquals(UsagePurpose.SUBAGENT, records[0].source.purpose)
        assertEquals("sess-m1", records[0].source.sessionKey)
        assertEquals(UsagePurpose.SUBAGENT, records[1].source.purpose)
    }

    @Test
    fun `metered adapter records failures and cancellations without swallowing them`() = runBlocking {
        val ledger = InMemoryModelUsageLedger()
        val failing = MeteredLlmApiAdapter(
            inner = FakeAdapter(chatBehavior = { throw IllegalStateException("boom") }),
            sink = ledger,
        )
        val cancelled = MeteredLlmApiAdapter(
            inner = FakeAdapter(chatBehavior = { throw CancellationException("stop") }),
            sink = ledger,
        )
        val tally = RunUsageTally()

        withContext(tally) {
            var threwIse = false
            try {
                failing.chat(testModel(), emptyList())
            } catch (_: IllegalStateException) {
                threwIse = true
            }
            assertTrue(threwIse)

            var threwCancel = false
            try {
                cancelled.chat(testModel(), emptyList())
            } catch (_: CancellationException) {
                threwCancel = true
            }
            assertTrue(threwCancel)
        }

        val snap = tally.snapshot()
        assertEquals(2, snap.calls)
        assertEquals(2, snap.failedCalls)
        assertEquals(0L, snap.inputTokens)

        val records = ledger.recentRecords()
        assertFalse(records[0].succeeded)
        assertFalse(records[0].cancelled)
        assertNull(records[0].usage)
        assertEquals("IllegalStateException", records[0].errorClass)

        assertFalse(records[1].succeeded)
        assertTrue(records[1].cancelled)
    }

    @Test
    fun `sink exceptions never break model calls`() = runBlocking {
        val brokenSink = ModelUsageSink { throw RuntimeException("sink down") }
        val adapter = MeteredLlmApiAdapter(inner = FakeAdapter(), sink = brokenSink)
        val result = adapter.chat(testModel(), emptyList())
        assertEquals("ok", result.content)
    }

    @Test
    fun `ledger clear resets cumulative tally`() = runBlocking {
        val ledger = InMemoryModelUsageLedger()
        val adapter = MeteredLlmApiAdapter(inner = FakeAdapter(), sink = ledger)
        adapter.chat(testModel(), emptyList())
        assertEquals(100L, ledger.totals.value.inputTokens)

        ledger.clear()
        assertEquals(0, ledger.totals.value.calls)
        assertEquals(0L, ledger.totals.value.inputTokens)

        adapter.chat(testModel(), emptyList())
        assertEquals(1, ledger.totals.value.calls)
        assertEquals(100L, ledger.totals.value.inputTokens)
    }
}
