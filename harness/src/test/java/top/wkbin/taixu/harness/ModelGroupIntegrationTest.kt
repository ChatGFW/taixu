package top.wkbin.taixu.harness

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.AppDatabase
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.RoomAiModelRepository
import top.wkbin.taixu.core.database.RoomHarnessRuntimeRepository
import top.wkbin.taixu.core.database.RoomHarnessSessionRepository
import top.wkbin.taixu.core.database.repository.RoomModelGroupRepository
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.datastore.ProviderPreferences
import top.wkbin.taixu.core.datastore.SettingsDataStore
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds
import top.wkbin.taixu.core.model.ModelGroupMember
import top.wkbin.taixu.core.security.SecretManager
import top.wkbin.taixu.core.tools.ProviderRepository
import top.wkbin.taixu.harness.compaction.CompactionManager
import top.wkbin.taixu.harness.events.AgentEventLogger
import top.wkbin.taixu.harness.projection.CurrentSessionTracker
import top.wkbin.taixu.harness.projection.LiveMessagePort
import top.wkbin.taixu.harness.projection.SessionStateMirrors
import top.wkbin.taixu.harness.routing.ModelFailoverTracker
import top.wkbin.taixu.harness.session.SessionModelSwitcher
import top.wkbin.taixu.harness.session.SessionTreeStore

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    shadows = [ModelGroupIntegrationTest.FakeSecrets::class],
    instrumentedPackages = ["top.wkbin.taixu.core.security"],
)
class ModelGroupIntegrationTest {

    @Implements(SecretManager::class, isInAndroidSdk = false)
    class FakeSecrets {
        @Implementation fun encrypt(value: String): String = "enc:$value"
        @Implementation fun decrypt(value: String): String = value.removePrefix("enc:")
    }

    private lateinit var db: AppDatabase
    private lateinit var models: RoomAiModelRepository
    private lateinit var groups: RoomModelGroupRepository
    private lateinit var sessions: RoomHarnessSessionRepository
    private lateinit var preferences: AgentPreferences
    private lateinit var providers: ProviderRepository
    private lateinit var tracker: ModelFailoverTracker
    private lateinit var resolver: ProviderModelResolver
    private var clockNow = 10_000L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        models = RoomAiModelRepository(db.aiModelDao())
        groups = RoomModelGroupRepository(db.modelGroupDao())
        sessions = RoomHarnessSessionRepository(db.harnessSessionDao())
        val settings = SettingsDataStore(context, SecretManager())
        preferences = AgentPreferences(settings)
        preferences.setDefaultReasoningDepth("auto")
        providers = ProviderRepository(ProviderPreferences(settings))
        tracker = ModelFailoverTracker { clockNow }
        resolver = ProviderModelResolver(providers, models, preferences, groups, tracker)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `group resolves multi-variant chain, respects cooldown, and cleans up deleted profiles`() = runBlocking {
        providers.setModelApiKeys("ref-gateway", listOf("key-gw"))
        providers.setModelApiKeys("ref-deepseek", listOf("key-ds"))
        models.upsert(
            AiModelEntity(
                id = "gw", name = "聚合网关", provider = "OpenRouter",
                model = "claude-sonnet-4,gpt-4o", baseUrl = "https://openrouter.ai/api/v1",
                secretRef = "ref-gateway", isActive = true, createdAt = 1L, contextTokens = 200_000,
            ),
        )
        models.upsert(
            AiModelEntity(
                id = "ds", name = "DeepSeek官方", provider = "DeepSeek",
                model = "deepseek-chat", baseUrl = "https://api.deepseek.com/v1",
                secretRef = "ref-deepseek", isActive = false, createdAt = 2L, contextTokens = 128_000,
            ),
        )
        groups.saveGroup(
            ModelGroup(
                id = "coding-main",
                name = "编程主力",
                fallbackPolicy = ModelFallbackPolicy.RETRYABLE_FAILURES,
                members = listOf(
                    ModelGroupMember(modelId = "gw", modelVariant = "claude-sonnet-4", sortOrder = 0),
                    ModelGroupMember(modelId = "gw", modelVariant = "gpt-4o", sortOrder = 1),
                    ModelGroupMember(modelId = "ds", modelVariant = null, sortOrder = 2),
                ),
            ),
        )

        val initial = resolver.resolveConfigured(ModelGroupIds.encode("coding-main"))
        assertEquals("claude-sonnet-4", initial.model)
        assertEquals("编程主力", initial.modelGroupName)
        assertEquals(listOf("gpt-4o", "deepseek-chat"), initial.fallbackCandidates.map { it.model })

        // Simulate primary hitting quota exhaustion in ProviderFailoverSession
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mirrors = SessionStateMirrors(CurrentSessionTracker())
        val logger = AgentEventLogger(preferences, AppLogger(context, SensitiveDataRedactor { it }))
        val failoverSession = ProviderFailoverSession(initial, tracker)
        val next = failoverSession.advanceOrNull(
            sessId = "s1",
            cause = LlmRateLimitException("insufficient_quota", quotaExhausted = true),
            stateMirrors = mirrors,
            agentEventLogger = logger,
        )
        assertNotNull(next)
        assertEquals("gpt-4o", next!!.model)

        // Subsequent turn immediately selects healthy gpt-4o first while claude-sonnet-4 stays at tail
        val secondTurn = resolver.resolveRequestedModel("编程主力")
        assertEquals("gpt-4o", secondTurn.model)
        assertEquals(listOf("deepseek-chat", "claude-sonnet-4"), secondTurn.fallbackCandidates.map { it.model })

        // Global group activation mutually excludes single-profile activation
        groups.activateGroup("coding-main")
        assertNull(models.activeModel())
        assertEquals("coding-main", groups.activeGroup()?.id)
        assertEquals("gpt-4o", resolver.resolveModel().model)

        models.activate("ds")
        assertNull(groups.activeGroup())
        assertEquals("ds", models.activeModel()?.id)

        // Deleting a profile cleans up its group membership rows automatically
        models.delete("gw")
        val remainingGroup = groups.findGroup("coding-main")!!
        assertEquals(listOf("ds"), remainingGroup.members.map { it.modelId })
    }

    @Test
    fun `SessionModelSwitcher binds group id and computes primary member context window`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val runtimeRepo = RoomHarnessRuntimeRepository(db.harnessRuntimeDao())
        val treeStore = SessionTreeStore(runtimeRepo, json, AppLogger(context, SensitiveDataRedactor { it }))
        val compaction = CompactionManager(runtimeRepo, json, treeStore)
        val appended = mutableListOf<HarnessMessage>()
        val port = object : LiveMessagePort {
            override suspend fun append(sessionId: String, message: HarnessMessage) { appended += message }
            override suspend fun publishPersisted(sessionId: String, message: HarnessMessage) { appended += message }
            override fun snapshot(sessionId: String): List<HarnessMessage> = appended
        }

        models.upsert(
            AiModelEntity(
                id = "m-claude", name = "Claude", provider = "Anthropic",
                model = "claude-sonnet-4", createdAt = 1L, contextTokens = 200_000,
            ),
        )
        models.upsert(
            AiModelEntity(
                id = "m-ds", name = "DeepSeek", provider = "DeepSeek",
                model = "deepseek-chat", createdAt = 2L, contextTokens = 64_000,
            ),
        )
        groups.saveGroup(
            ModelGroup(
                id = "g1",
                name = "主力容灾组",
                members = listOf(
                    ModelGroupMember("m-claude", sortOrder = 0),
                    ModelGroupMember("m-ds", sortOrder = 1),
                ),
            ),
        )
        sessions.upsert(
            HarnessSessionEntity(
                id = "sess-1", title = "测试", createdAt = 1L, updatedAt = 1L, modelId = "m-ds",
            ),
        )

        val switcher = SessionModelSwitcher(
            sessionDao = sessions,
            modelDao = models,
            settingsDataStore = preferences,
            compactionManager = compaction,
            providerClient = null,
            messagePort = port,
            modelGroupRepository = groups,
        )

        val switched = switcher.switchToGroup("sess-1", "g1")
        assertTrue(switched.switched)
        assertEquals(200_000, switched.toContextTokens)

        val persisted = sessions.findById("sess-1")!!
        assertEquals("group:g1", persisted.modelId)
        assertNull(persisted.modelVariant)

        val event = appended.single() as ModelSwitchEvent
        assertTrue(event.toLabel.contains("主力容灾组"))
        assertFalse(switcher.switchToGroup("sess-1", "g1").switched)
    }
}
