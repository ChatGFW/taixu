package top.wkbin.taixu.harness.memory

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.core.database.AgentContextRepository
import top.wkbin.taixu.core.database.AgentMemoryEntity
import top.wkbin.taixu.core.database.AgentPlanEntity
import top.wkbin.taixu.core.database.AgentScratchpadEntity
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.harness.prompt.MemoryRecallSelector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

class HybridSemanticMemoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun memory(
        id: String,
        key: String,
        value: String,
        scope: String = "project",
        updatedAt: Long = 1_000_000L,
    ) = AgentMemoryEntity(
        id = id,
        scope = scope,
        kind = "fact",
        key = key,
        value = value,
        updatedAt = updatedAt,
    )

    @Test
    fun `local vectorizer produces unit vectors and bridges chinese english concepts`() {
        val zhDark = LocalSemanticVectorizer.embed("深色暗黑主题配色规范")
        val enDark = LocalSemanticVectorizer.embed("dark theme palette convention")
        val unrelated = LocalSemanticVectorizer.embed("数据库连接池 SQLite 迁移步骤")

        assertEquals(LocalSemanticVectorizer.DIM, zhDark.size)
        val normSq = zhDark.sumOf { it.toDouble() * it.toDouble() }
        assertTrue("Expected unit vector norm ~1.0, got $normSq", abs(normSq - 1.0) < 1e-4)

        val simCross = LocalSemanticVectorizer.cosine(zhDark, enDark)
        val simUnrelated = LocalSemanticVectorizer.cosine(zhDark, unrelated)
        assertTrue("Cross-lingual semantic similarity ($simCross) should beat unrelated ($simUnrelated)", simCross > simUnrelated + 0.20)
    }

    @Test
    fun `vector index caches hits across reloads and invalidates on text edit`() = runBlocking {
        val dir = tempFolder.newFolder("vec_cache")
        var computeCalls = 0

        val index1 = MemoryVectorIndex(dir, json)
        val itemV1 = listOf(MemoryVectorItem("m1", "gradle build config", 10L))
        val first = index1.getOrCompute(itemV1, "local-hash-v1") { texts ->
            computeCalls++
            texts.map { LocalSemanticVectorizer.embed(it) }
        }
        assertNotNull(first)
        assertEquals(1, computeCalls)

        // Reload from disk with unchanged content -> zero recomputes
        val index2 = MemoryVectorIndex(dir, json)
        val second = index2.getOrCompute(itemV1, "local-hash-v1") { texts ->
            computeCalls++
            texts.map { LocalSemanticVectorizer.embed(it) }
        }
        assertNotNull(second)
        assertEquals(1, computeCalls)
        assertEquals(1, index2.stats().entryCount)

        // Modified content triggers recompute
        val itemV2 = listOf(MemoryVectorItem("m1", "gradle release signing config", 20L))
        index2.getOrCompute(itemV2, "local-hash-v1") { texts ->
            computeCalls++
            texts.map { LocalSemanticVectorizer.embed(it) }
        }
        assertEquals(2, computeCalls)
    }

    @Test
    fun `remote openai embedding provider handles 200 and trips circuit after failures`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"index":1,"embedding":[0.0,3.0,4.0]},{"index":0,"embedding":[1.0,0.0,0.0]}]}"""),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("err1"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("err2"))
        server.start()

        try {
            val provider = OpenAiCompatibleEmbeddingProvider(OkHttpClient(), json)
            val cfg = EmbeddingEndpointConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "BAAI/bge-m3",
                apiKey = "sk-test",
            )
            val ok = provider.embed(listOf("first", "second"), cfg)
            assertNotNull(ok)
            assertEquals(2, ok!!.size)
            assertEquals(1.0f, ok[0][0], 1e-4f)
            assertEquals(0.6f, ok[1][1], 1e-4f)
            assertEquals(0.8f, ok[1][2], 1e-4f)

            val recorded = server.takeRequest()
            assertEquals("Bearer sk-test", recorded.getHeader("Authorization"))
            assertTrue(recorded.path!!.endsWith("/v1/embeddings"))

            // Two consecutive 500s open circuit breaker
            assertNull(provider.embed(listOf("a"), cfg))
            assertNull(provider.embed(listOf("b"), cfg))
            assertTrue(provider.isCircuitOpen())
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `remote embedding testConnection reports dimensions on 200 and http error on 401`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"index":0,"embedding":[1.0,2.0,3.0,4.0]}]}"""),
        )
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        server.start()

        try {
            val provider = OpenAiCompatibleEmbeddingProvider(OkHttpClient(), json)
            val cfg = EmbeddingEndpointConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "BAAI/bge-m3",
                apiKey = "sk-test",
            )
            val ok = provider.testConnection(cfg)
            assertTrue(ok.ok)
            assertEquals(4, ok.dimensions)
            assertTrue(ok.message.contains("4 维"))

            val fail = provider.testConnection(cfg)
            assertTrue(!fail.ok)
            assertTrue(fail.message.contains("401"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `hybrid ranker recalls cross lingual memories and suppresses generic queries`() = runBlocking {
        val dir = tempFolder.newFolder("hybrid_ranker")
        val now = 2_000_000L
        val candidates = listOf(
            memory("m_theme", "ui.theme", "always follow dark theme palette and oled colors", updatedAt = now),
            memory("m_db", "db.schema", "SQLite Room migration requires schema bump", updatedAt = now),
            memory("m_audio", "audio.vad", "lightweight audio vad suppresses white noise", updatedAt = now),
        )

        val index = MemoryVectorIndex(dir, json)
        val remote = OpenAiCompatibleEmbeddingProvider(OkHttpClient(), json)
        val ranker = HybridMemoryRanker(
            vectorIndex = index,
            remoteProvider = remote,
            configOverride = { LightweightAiConfig(hybridMemoryEnabled = true) },
        )
        val selector = MemoryRecallSelector(FakeMemoryRepo(candidates), hybridRanker = ranker)

        // Zero lexical overlap in Chinese vs English doc, yet concept bridge recalls m_theme
        val recalled = selector.recallBlock("project-1", "session-1", "暗色深色主题配色要求是什么")
        assertTrue("Expected cross-lingual recall block to include m_theme, got:\n$recalled", recalled.contains("ui.theme"))

        // Generic turn stays suppressed
        assertTrue(selector.recallBlock("project-1", "session-1", "继续").isEmpty())
        assertTrue(selector.recallBlock("project-1", "session-1", "ok").isEmpty())
    }

    private class FakeMemoryRepo(
        private val items: List<AgentMemoryEntity>,
    ) : AgentContextRepository {
        override suspend fun saveMemory(memory: AgentMemoryEntity) = Unit
        override suspend fun getMemoryById(id: String): AgentMemoryEntity? = null
        override suspend fun getMemoryByKey(key: String, scope: String, ownerId: String): AgentMemoryEntity? = null
        override suspend fun getMemoryBySubjectKey(subjectKey: String, scope: String, ownerId: String): AgentMemoryEntity? = null
        override suspend fun getMemoriesForContext(projectOwnerId: String, sessionId: String, limit: Int) = items
        override suspend fun countMemories(scope: String, ownerId: String) = items.size
        override fun observeAllMemories(): Flow<List<AgentMemoryEntity>> = flowOf(items)
        override suspend fun searchMemories(query: String, projectOwnerId: String, sessionId: String, limit: Int) = items
        override suspend fun getPinnedMemories(projectOwnerId: String, sessionId: String) = emptyList<AgentMemoryEntity>()
        override suspend fun getFreshMemories(projectOwnerId: String, sessionId: String, pinned: Boolean, now: Long, limit: Int) = items
        override suspend fun touchMemory(id: String, now: Long) = Unit
        override suspend fun deleteMemoryById(id: String) = Unit
        override suspend fun deleteMemoryByKey(key: String, scope: String, ownerId: String) = Unit
        override suspend fun savePlan(plan: AgentPlanEntity) = Unit
        override suspend fun getPlanBySession(sessionId: String): AgentPlanEntity? = null
        override suspend fun getActivePlan(sessionId: String): AgentPlanEntity? = null
        override fun observeActivePlan(sessionId: String): Flow<AgentPlanEntity?> = flowOf(null)
        override suspend fun deletePlanBySession(sessionId: String) = Unit
        override suspend fun saveScratchpad(scratchpad: AgentScratchpadEntity) = Unit
        override suspend fun getScratchpad(sessionId: String, key: String): AgentScratchpadEntity? = null
        override suspend fun listScratchpads(sessionId: String) = emptyList<AgentScratchpadEntity>()
        override suspend fun deleteScratchpad(sessionId: String, key: String) = Unit
        override suspend fun clearScratchpads(sessionId: String) = Unit
    }
}
