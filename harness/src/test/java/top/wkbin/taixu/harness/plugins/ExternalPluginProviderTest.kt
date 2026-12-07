package top.wkbin.taixu.harness.plugins

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import top.wkbin.taixu.harness.*
import top.wkbin.taixu.harness.core.LlmApi

class ExternalPluginProviderTest {
    private val model = ModelConfig("Offline", "plugin.example.sample.offline", "test", "https://plugin.invalid", null)
    @Test fun transcriptAndModelHintsReachExternalProviderWithoutSecrets() = runTest {
        var observed: JsonObject? = null
        val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS) { arguments ->
            observed = arguments
            PluginToolOutput(true, """{"content":"done","reasoning":"thought","toolCalls":[{"id":"call","name":"use_capability","arguments":{"action":"list"}}]}""")
        }
        val messages = listOf(ApiMessage("user", "hello"))
        val result = adapter.chat(model, messages)
        assertEquals("done", result.content)
        assertEquals("thought", result.reasoningContent)
        assertEquals("use_capability", result.toolCalls.single().name)
        assertEquals(setOf("model", "messages", "temperature", "maxTokens", "tools"), observed!!.keys)
        assertEquals("hello", observed!!["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonPrimitive.content)
    }
    @Test fun hostKeysAreRejectedBeforeAnyMcpInvocation() = runTest {
        var calls = 0
        val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS) { calls++; error("Must not run") }
        try { adapter.chat(model.copy(apiKey = "private-host-key"), emptyList()); fail("Expected rejection") }
        catch (_: IllegalArgumentException) { }
        assertEquals(0, calls)
    }
    @Test fun bufferedStreamingPreservesReasoningAndText() = runTest {
        val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS) { PluginToolOutput(true, """{"content":"result","reasoning":"reason"}""") }
        val deltas = mutableListOf<String>()
        val thoughts = mutableListOf<String>()
        val result = adapter.chatStream(model, emptyList(), thoughts::add, {}, deltas::add)
        assertEquals(listOf("result"), deltas)
        assertEquals(listOf("reason"), thoughts)
        assertEquals("result", result.content)
    }
    @Test fun malformedUnknownAndOversizedResponsesDoNotBecomeToolCalls() = runTest {
        listOf("""{"content":"bad","hostGrant":true}""", """{"toolCalls":{}}""",
            """{"toolCalls":[{"id":true,"name":"run","arguments":{}}]}""").forEach { text ->
            val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS) { PluginToolOutput(true, text) }
            try { adapter.chat(model, emptyList()); fail("Expected rejection") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun utf8RequestBudgetRejectsLargeTranscriptsBeforeInvokingMcp() = runTest {
        var calls = 0
        val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS) { calls++; error("Must not run") }
        try { adapter.chat(model, listOf(ApiMessage("user", "中".repeat(100_000)))); fail("Expected rejection") }
        catch (_: IllegalArgumentException) { }
        assertEquals(0, calls)
    }

    @Test fun taskBudgetGuardBlocksOverBudgetPluginAndSettlesReportedUsage() = runTest {
        var limit = 10L
        var used = 0L
        var held = 0L
        var blockedReason: String? = null
        val reservations = mutableMapOf<String, Long>()
        val repo = object : top.wkbin.taixu.core.database.repository.TaskBudgetRepository {
            override fun observe(groupId: String) = kotlinx.coroutines.flow.emptyFlow<List<top.wkbin.taixu.core.model.bot.TaskBudgetState>>()
            override suspend fun forSession(sessionId: String) = if (sessionId == "s1") {
                top.wkbin.taixu.core.model.bot.TaskBudgetState("b1", "g1", "Task", limit, used, held, 0, 1L)
            } else null
            override suspend fun reserve(sessionId: String, requestId: String, tokens: Long): Boolean {
                if (used + held + tokens > limit) {
                    throw top.wkbin.taixu.core.model.bot.TaskBudgetExceededException("预算不足")
                }
                reservations[requestId] = tokens
                held += tokens
                return true
            }
            override suspend fun settle(requestId: String, tokens: Long, known: Boolean) {
                val reserved = reservations.remove(requestId) ?: return
                held -= reserved
                used += tokens
            }
            override suspend fun setDefault(groupId: String, tokens: Long) = Unit
            override suspend fun setLimit(groupId: String, id: String, tokens: Long) { limit = tokens }
            override suspend fun block(sessionId: String, reason: String) { blockedReason = reason }
        }
        val guard = top.wkbin.taixu.harness.bot.TaskBudgetGuard(repo)
        var calls = 0
        val adapter = ExternalPluginProvider(LlmApi.OPENAI_COMPLETIONS, guard) {
            calls++
            PluginToolOutput(true, """{"content":"ok","usage":{"inputTokens":25,"outputTokens":10}}""")
        }
        val messages = listOf(ApiMessage("user", "hello"))
        val exceeded = runCatching {
            kotlinx.coroutines.withContext(top.wkbin.taixu.harness.bot.TaskBudgetContext("s1")) {
                adapter.chat(model.copy(maxTokens = 64), messages)
            }
        }.exceptionOrNull()
        assertTrue(exceeded is top.wkbin.taixu.core.model.bot.TaskBudgetExceededException)
        assertEquals(0, calls)
        assertEquals("预算不足", blockedReason)

        limit = 100_000L
        val result = kotlinx.coroutines.withContext(top.wkbin.taixu.harness.bot.TaskBudgetContext("s1")) {
            adapter.chat(model.copy(maxTokens = 64), messages)
        }
        assertEquals("ok", result.content)
        assertEquals(1, calls)
        assertEquals(35L, used)
        assertEquals(0L, held)
    }
}
