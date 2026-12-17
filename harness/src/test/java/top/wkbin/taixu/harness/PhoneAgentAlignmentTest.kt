package top.wkbin.taixu.harness

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.model.workflow.PhoneOperationWorkflow
import top.wkbin.taixu.core.network.NetworkSwitchedIOException
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ChatResult
import top.wkbin.taixu.harness.LlmApiAdapter
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.core.LlmApi

class PhoneAgentAlignmentTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `turn parser extracts inline add_memory and allows deterministic same-screen batching`() {
        val raw = """
            <think>先点邮箱框输入账号，再把密码保险箱里的工作密码填进密码框</think>
            <add_memory>订单号 #TX-8848，收件人张三</add_memory>
            <answer>
            do(action="Type", index=3, text="alice@example.com")
            do(action="Type_Secret", index=4, secret_id="work_email_pwd")
            do(action="Tap", index=7)
            </answer>
        """.trimIndent()

        // Single-action legacy parser continues rejecting multi-action answers.
        assertNull(parsePhoneAgentAction(raw))

        val parsed = PhoneAgentTurnParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("先点邮箱框输入账号，再把密码保险箱里的工作密码填进密码框", parsed!!.thought)
        assertEquals(listOf("订单号 #TX-8848，收件人张三"), parsed.addedMemory)
        assertEquals(
            listOf(
                PhoneAgentAction.Type("alice@example.com", index = 3),
                PhoneAgentAction.TypeSecret("work_email_pwd", index = 4),
                PhoneAgentAction.Tap(-1, -1, index = 7),
            ),
            parsed.actions,
        )
    }

    @Test
    fun `turn parser rejects non-batchable navigation combinations and formats repair prompt`() {
        val invalidCombo = """
            <answer>
            do(action="Back")
            finish(message="完成")
            </answer>
        """.trimIndent()
        assertNull(PhoneAgentTurnParser.parse(invalidCombo))

        val unclosed = "<think>没闭合标签 do(action=\"Tap\", index=1)"
        assertNull(PhoneAgentTurnParser.parse(unclosed))
        val repair = PhoneAgentTurnParser.formatMalformedRepairPrompt(unclosed)
        assertTrue(repair.contains("<think>"))
        assertTrue(repair.contains("Type_Secret"))
    }

    @Test
    fun `trajectory recorder writes split latency jsonl and redacts secret values`() {
        val dir = Files.createTempDirectory("phone-traj-test").toFile()
        try {
            var now = 1710000000123L
            val recorder = PhoneAgentTrajectoryRecorder(
                rootDir = dir,
                redact = { text -> text.replace("SuperSecretValue99", "[secret:work_pwd]") },
                clock = { now++ },
            )
            val run = recorder.startRun("default", "登录 SuperSecretValue99 账号", "com.example.app", "glm-phone", "phone-agent")
            run.recordStep(
                step = 1,
                thought = "聚焦输入框并注入密码 SuperSecretValue99",
                memoryAdded = listOf("已定位登录页"),
                actions = listOf(PhoneAgentAction.TypeSecret("work_pwd", index = 5)),
                outcomes = listOf("已注入零明文凭据 (id=work_pwd)"),
                uiNodeCount = 18,
                stateMs = 42L,
                llmMs = 680L,
                injectMs = 195L,
                frameSha256 = "abcdef1234567890",
            )
            run.recordFinish(success = true, steps = 1, reason = "登录成功 SuperSecretValue99")

            val lines = run.file.readLines()
            assertEquals(3, lines.size)
            val fullText = lines.joinToString("\n")
            assertFalse(fullText.contains("SuperSecretValue99"))
            assertTrue(fullText.contains("[secret:work_pwd]"))

            val stepObj = json.parseToJsonElement(lines[1]).jsonObject
            assertEquals("step", stepObj["type"]?.jsonPrimitive?.content)
            assertEquals(42L, stepObj["state_ms"]?.jsonPrimitive?.content?.toLong())
            assertEquals(680L, stepObj["llm_ms"]?.jsonPrimitive?.content?.toLong())
            assertEquals(195L, stepObj["inject_ms"]?.jsonPrimitive?.content?.toLong())
            assertEquals(18, stepObj["ui_node_count"]?.jsonPrimitive?.content?.toInt())
            val actionSummary = stepObj["actions"]!!.jsonArray[0].jsonPrimitive.content
            assertEquals("TypeSecret id=work_pwd index=5", actionSummary)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `workflow builder supports recorded TypeSecret without storing plaintext variable`() {
        val opLaunch = PhoneAgentAction.Launch("com.example.app").workflowOperation(900L, resolvedPackage = "com.example.app")!!
        val opSecret = PhoneAgentAction.TypeSecret("corp_sso_pwd", index = 2).workflowOperation(500L)!!
        val workflow = PhoneOperationWorkflow.create("wf_1", "SSO 登录重放", listOf(opLaunch, opSecret))
        assertTrue(workflow.nodes.any { it.config["action"] == "virtual_screen_type_secret" && it.config["secret_id"] == "corp_sso_pwd" })
        assertTrue(workflow.defaultVariables.isEmpty())
    }

    @Test
    fun `provider transport retries once transparently when network switches before deltas arrive`() = runBlocking {
        val chatAttempts = AtomicInteger(0)
        val streamAttempts = AtomicInteger(0)
        val fakeAdapter = object : LlmApiAdapter {
            override val api: LlmApi = LlmApi.OPENAI_COMPLETIONS

            override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult {
                if (chatAttempts.incrementAndGet() == 1) {
                    throw NetworkSwitchedIOException()
                }
                return ChatResult(content = "recovered-chat", toolCalls = emptyList())
            }

            override suspend fun chatStream(
                model: ModelConfig,
                messages: List<ApiMessage>,
                onReasoning: (String) -> Unit,
                onToolProgress: (ToolCallStreamProgress) -> Unit,
                onDelta: (String) -> Unit,
            ): ChatResult {
                if (streamAttempts.incrementAndGet() == 1) {
                    throw NetworkSwitchedIOException()
                }
                onDelta("recovered-stream")
                return ChatResult(content = "recovered-stream", toolCalls = emptyList())
            }
        }

        fun unusedAdapter(api: LlmApi) = object : LlmApiAdapter {
            override val api: LlmApi = api
            override suspend fun chat(model: ModelConfig, messages: List<ApiMessage>): ChatResult = error("unused")
            override suspend fun chatStream(
                model: ModelConfig,
                messages: List<ApiMessage>,
                onReasoning: (String) -> Unit,
                onToolProgress: (ToolCallStreamProgress) -> Unit,
                onDelta: (String) -> Unit,
            ): ChatResult = error("unused")
        }
        val transport = ProviderTransport(
            client = OkHttpClient(),
            json = json,
            adapters = {
                LlmApiRegistry(
                    listOf(
                        fakeAdapter,
                        unusedAdapter(LlmApi.OPENAI_RESPONSES),
                        unusedAdapter(LlmApi.ANTHROPIC_MESSAGES),
                        unusedAdapter(LlmApi.GEMINI_GENERATE_CONTENT),
                    ),
                )
            },
        )
        val model = ModelConfig(name = "test", provider = "openai", model = "gpt-test", baseUrl = "https://api.example.com/v1", apiKey = "sk-test")
        val msgs = listOf(ApiMessage(role = "user", content = "ping"))

        val chatRes = transport.chat(model, msgs)
        assertEquals("recovered-chat", chatRes.content)
        assertEquals(2, chatAttempts.get())

        val deltas = StringBuilder()
        val streamRes = transport.chatStream(model, msgs, onDelta = { deltas.append(it) })
        assertEquals("recovered-stream", streamRes.content)
        assertEquals("recovered-stream", deltas.toString())
        assertEquals(2, streamAttempts.get())
    }
}
