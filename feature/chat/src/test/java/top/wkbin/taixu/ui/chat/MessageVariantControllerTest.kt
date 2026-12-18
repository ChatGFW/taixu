package top.wkbin.taixu.ui.chat

import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.database.HarnessEntryHeader
import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.session.InteractiveSessionControl
import top.wkbin.taixu.harness.session.MessageVariantService
import top.wkbin.taixu.harness.session.MessageVariantSwitcher

class MessageVariantControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val sessionId = MutableStateFlow("s1")
    private val running = MutableStateFlow(false)
    private val messages = MutableStateFlow<List<HarnessMessage>>(
        listOf(UserMessage("u1", 1L, "hi"), AssistantText("a1", 2L, "first")),
    )
    private val headersBySession = mutableMapOf(
        "s1" to listOf(
            HarnessEntryHeader(1L, "u1", null, 1L, "message", "user"),
            HarnessEntryHeader(2L, "a1", "u1", 2L, "message", "assistant"),
            HarnessEntryHeader(3L, "a2", "u1", 3L, "message", "assistant"),
        ),
        "s2" to listOf(
            HarnessEntryHeader(1L, "u2", null, 1L, "message", "user"),
            HarnessEntryHeader(2L, "b1", "u2", 2L, "message", "assistant"),
        ),
    )

    private val unusedControl = Proxy.newProxyInstance(
        InteractiveSessionControl::class.java.classLoader,
        arrayOf(InteractiveSessionControl::class.java),
    ) { _, method, _ -> error("Unexpected call ${method.name}") } as InteractiveSessionControl

    private val control = object : InteractiveSessionControl by unusedControl {
        override val currentSessionId = this@MessageVariantControllerTest.sessionId
        override val messages = this@MessageVariantControllerTest.messages
        override val running = this@MessageVariantControllerTest.running
    }

    private val unusedRepo = Proxy.newProxyInstance(
        HarnessRuntimeRepository::class.java.classLoader,
        arrayOf(HarnessRuntimeRepository::class.java),
    ) { _, method, _ -> error("Unexpected repo call ${method.name}") } as HarnessRuntimeRepository

    private var headerQueries = 0
    private val repo = object : HarnessRuntimeRepository by unusedRepo {
        override suspend fun listEntryHeaders(sessionId: String): List<HarnessEntryHeader> {
            headerQueries++
            return headersBySession[sessionId].orEmpty()
        }

        override fun observeLanes(sessionId: String): Flow<List<HarnessLaneEntity>> = flowOf(emptyList())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `running retains snapshot without querying and clears only on session switch`() = runBlocking {
        val controller = MessageVariantController(scope, control, MessageVariantService(repo)) {}
        val initial = withTimeout(2_000) {
            controller.messageVariants.first { it.containsKey("a1") }
        }
        assertEquals(2, initial["a1"]?.count)
        val baselineQueries = headerQueries

        val collectJob = scope.launch { controller.messageVariants.collect {} }
        running.value = true
        messages.value = listOf(UserMessage("u1", 1L, "hi"), AssistantText("a1", 2L, "first"), UserMessage("u_new", 4L, "next"))
        delay(50)
        assertEquals(2, controller.messageVariants.value["a1"]?.count)
        assertEquals(baselineQueries, headerQueries)

        running.value = false
        val refreshed = withTimeout(2_000) {
            while (headerQueries == baselineQueries) delay(10)
            controller.messageVariants.value
        }
        assertEquals(2, refreshed["a1"]?.count)

        running.value = true
        sessionId.value = "s2"
        messages.value = listOf(UserMessage("u2", 1L, "other"))
        withTimeout(2_000) {
            controller.messageVariants.first { it.isEmpty() }
        }
        assertTrue(controller.messageVariants.value.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `toolStepsVariantSwitcher ignores reasoning step when AssistantText item is rendered`() {
        val switcher = MessageVariantSwitcher("u1", "a1", 1, 2, null, "a2")
        val variants = mapOf("a1" to switcher)
        val reasoningStep = ChatRenderItem.ReasoningItem("a1", "thinking", null, 1)
        val toolCall = ToolCall("tc1", 2L, HarnessTool.READ)
        val toolStep = ChatRenderItem.MessageItem(toolCall, 2)
        val stepsItem = ToolStepsItem(listOf(reasoningStep, toolStep))
        val assistantItem = ChatRenderItem.MessageItem(AssistantText("a1", 3L, "answer"), 3)
        val renderedAssistantIds = renderedAssistantTextIds(listOf(stepsItem, assistantItem))

        assertNull(toolStepsVariantSwitcher(stepsItem, variants, renderedAssistantIds))
        assertEquals(
            stepsItem.stableKey,
            renderItemKey(stepsItem, variants, renderedAssistantIds),
        )
        assertEquals(
            switcher,
            toolStepsVariantSwitcher(stepsItem, variants, emptySet()),
        )
    }
}
