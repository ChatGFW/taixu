package top.wkbin.taixu.harness.diagnostics

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.ChatUsage

class PromptCacheMonitorTest {

    @Test
    fun `detects unexpected system prompt and history prefix drift while treating compaction as expected`() {
        val store = RequestDiagnosticsStore(SecretRedactor())

        store.record(
            sessionId = "s1",
            operationId = "op1",
            round = 1,
            attempt = 1,
            protocol = "anthropic",
            body = """{"model":"claude","system":"static-v1","tools":[{"name":"read"}],"messages":[{"role":"user","content":"u1"},{"role":"assistant","content":"a1"}]}""",
            bodyBytes = 200,
        )
        assertNull(store.recordCacheUsage("s1", "op1", 1, 1, ChatUsage(inputTokens = 5_000, cacheReadTokens = 4_500)))

        // Round 2: system prompt mutated unexpectedly without compaction or model change
        store.record(
            sessionId = "s1",
            operationId = "op1",
            round = 2,
            attempt = 1,
            protocol = "anthropic",
            body = """{"model":"claude","system":"static-v2-mutated","tools":[{"name":"read"}],"messages":[{"role":"user","content":"u1"},{"role":"assistant","content":"a1"},{"role":"user","content":"u2"}]}""",
            bodyBytes = 240,
        )
        val systemBreak = store.recordCacheUsage("s1", "op1", 2, 1, ChatUsage(inputTokens = 5_200, cacheReadTokens = 0))
        assertNotNull(systemBreak)
        assertTrue(systemBreak!!.unexpected)
        assertEquals(PromptCacheBreakReason.SYSTEM_PROMPT_DRIFT, systemBreak.reason)
        assertEquals(4_500L, systemBreak.tokenDrop)

        // Round 3: compaction occurred -> classified as expected invalidation, not unexpected break
        val compactedGov = ContextGovernanceReport(
            budgetTokens = 100_000,
            compactionEnabled = true,
            contributions = emptyList(),
            stages = listOf(ContextStageUsage(ContextStage.COMPACTION, 10, 2, 8_000, 1_000, changedMessages = 8)),
            decisions = emptyList(),
            omittedDecisionCount = 0,
            estimatedFinalMessageTokens = 1_000,
            estimatedFinalMessageBytes = 4_000,
        )
        store.record(
            sessionId = "s1",
            operationId = "op1",
            round = 3,
            attempt = 1,
            protocol = "anthropic",
            body = """{"model":"claude","system":"static-v2-mutated\nsummary","tools":[{"name":"read"}],"messages":[{"role":"user","content":"u3"}]}""",
            bodyBytes = 180,
            governance = compactedGov,
        )
        store.recordCacheUsage("s1", "op1", 2, 1, ChatUsage(inputTokens = 5_200, cacheReadTokens = 4_000))
        store.record(
            sessionId = "s1",
            operationId = "op1",
            round = 3,
            attempt = 1,
            protocol = "anthropic",
            body = """{"model":"claude","system":"static-v2-mutated\nsummary","tools":[{"name":"read"}],"messages":[{"role":"user","content":"u3"}]}""",
            bodyBytes = 180,
            governance = compactedGov,
        )
        val compactBreak = store.recordCacheUsage("s1", "op1", 3, 1, ChatUsage(inputTokens = 1_500, cacheReadTokens = 500))
        assertNotNull(compactBreak)
        assertFalse(compactBreak!!.unexpected)
        assertEquals(PromptCacheBreakReason.CONTEXT_COMPACTED, compactBreak.reason)

        val stats = store.promptCacheStats.value.getValue("s1")
        assertEquals(1, stats.unexpectedCacheBreaks)
        assertEquals(1, stats.expectedInvalidations)
    }

    @Test
    fun `boundary splits static cache block from dynamic tail for anthropic`() {
        val raw = "Static rules${PromptCacheBoundary.DYNAMIC_MARKER}Dynamic tail"
        val cacheCtrl = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("ephemeral"))
        }
        val blocks = PromptCacheBoundary.anthropicSystemElement(raw, cachingEnabled = true, cacheControl = cacheCtrl).jsonArray
        assertEquals(2, blocks.size)
        assertEquals("Static rules", blocks[0].jsonObject["text"]?.jsonPrimitive?.content)
        assertNotNull(blocks[0].jsonObject["cache_control"])
        assertEquals("Dynamic tail", blocks[1].jsonObject["text"]?.jsonPrimitive?.content)
        assertNull(blocks[1].jsonObject["cache_control"])

        val plain = PromptCacheBoundary.anthropicSystemElement(raw, cachingEnabled = false, cacheControl = cacheCtrl).jsonPrimitive.content
        assertEquals("Static rules\n\nDynamic tail", plain)
    }
}
