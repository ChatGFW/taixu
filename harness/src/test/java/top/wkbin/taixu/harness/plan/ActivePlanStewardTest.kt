package top.wkbin.taixu.harness.plan

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.database.AgentContextRepository
import top.wkbin.taixu.core.database.AgentMemoryEntity
import top.wkbin.taixu.core.database.AgentPlanEntity
import top.wkbin.taixu.core.database.AgentScratchpadEntity
import top.wkbin.taixu.core.model.RunMode

class ActivePlanStewardTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun sampleSteps() =
        """[{"id":"1","title":"排查根因","status":"in_progress"},{"id":"2","title":"修复逻辑","status":"pending"},{"id":"3","title":"构建验证","status":"pending"}]"""

    @Test
    fun `advance with no args auto-completes current step and promotes next`() {
        val after1 = ActivePlanMutator.advance(sampleSteps(), buildJsonObject { put("action", "advance") }, null)
        val s1 = ActivePlanMutator.summarize(after1)
        assertEquals(1, s1.completed)
        assertEquals("completed", s1.steps[0].status)
        assertEquals("in_progress", s1.steps[1].status)
        assertEquals("pending", s1.steps[2].status)

        val after2 = ActivePlanMutator.advance(after1, buildJsonObject { put("action", "advance") }, null)
        val s2 = ActivePlanMutator.summarize(after2)
        assertEquals(2, s2.completed)
        assertEquals("in_progress", s2.steps[2].status)

        val after3 = ActivePlanMutator.advance(after2, buildJsonObject { put("action", "advance") }, null)
        val s3 = ActivePlanMutator.summarize(after3)
        assertEquals(3, s3.completed)
        assertFalse(ActivePlanMutator.hasIncompleteSteps(after3))
    }

    @Test
    fun `advance supports step_id and completed_steps batch`() {
        val afterSingle = ActivePlanMutator.advance(
            sampleSteps(),
            buildJsonObject { put("action", "advance"); put("step_id", "2") },
            null,
        )
        val singleSummary = ActivePlanMutator.summarize(afterSingle)
        assertEquals("in_progress", singleSummary.steps[0].status)
        assertEquals("completed", singleSummary.steps[1].status)
        assertEquals("pending", singleSummary.steps[2].status)

        val afterBatch = ActivePlanMutator.advance(
            sampleSteps(),
            buildJsonObject {
                put("action", "advance")
                put("completed_steps", buildJsonArray { add(json.parseToJsonElement("\"1\"")); add(json.parseToJsonElement("\"2\"")) })
            },
            null,
        )
        val batchSummary = ActivePlanMutator.summarize(afterBatch)
        assertEquals(2, batchSummary.completed)
        assertEquals("in_progress", batchSummary.steps[2].status)
    }

    @Test
    fun `advance merges partial steps array without dropping existing steps`() {
        val partial = json.parseToJsonElement("""[{"id":"2","title":"修复逻辑","status":"completed"}]""")
        val mergedJson = ActivePlanMutator.advance(
            sampleSteps(),
            buildJsonObject { put("action", "advance"); put("steps", partial) },
            null,
        )
        val summary = ActivePlanMutator.summarize(mergedJson)
        assertEquals(3, summary.total)
        assertEquals(1, summary.completed)
        assertEquals("completed", summary.steps[1].status)
    }

    @Test
    fun `advance unwraps stringified json and handles status completed`() {
        val normalized = ActivePlanMutator.normalizeStepsJson(
            json.parseToJsonElement(""""[{\"id\":\"1\",\"title\":\"A\",\"status\":\"pending\"}]""""),
        )
        assertEquals(1, ActivePlanMutator.summarize(normalized).total)

        val allDone = ActivePlanMutator.advance(
            sampleSteps(),
            buildJsonObject { put("action", "advance"); put("status", "completed") },
            "completed",
        )
        assertEquals(3, ActivePlanMutator.summarize(allDone).completed)
    }

    @Test
    fun `ephemeral reminder triggers after 3 non-plan tool rounds and resets cooldown`() = runBlocking {
        var clock = 1_000L
        val repo = InMemoryPlanRepo()
        repo.savePlan(AgentPlanEntity("s1", "排查问题", sampleSteps(), "active", updatedAt = clock))
        val steward = ActivePlanSteward(repo, now = { clock })
        val monitor = steward.beginRun("s1", runStartedAt = 900L)

        monitor.onToolRoundCompleted(1) // baseline seen (roundsWithoutPlanSync = 0)
        assertTrue(monitor.ephemeralReminder().isEmpty())
        monitor.onToolRoundCompleted(1) // 1
        monitor.onToolRoundCompleted(1) // 2
        assertTrue(monitor.ephemeralReminder().isEmpty())
        monitor.onToolRoundCompleted(1) // 3 -> nudge
        val reminder = monitor.ephemeralReminder()
        assertEquals(1, reminder.size)
        assertTrue(reminder.first().content.orEmpty().contains("<plan_sync_reminder>"))
        // Cooldown reset
        assertTrue(monitor.ephemeralReminder().isEmpty())

        // Updating plan resets counter
        clock = 2_000L
        repo.savePlan(AgentPlanEntity("s1", "排查问题", sampleSteps(), "active", updatedAt = clock))
        monitor.onToolRoundCompleted(1)
        monitor.onToolRoundCompleted(1)
        assertTrue(monitor.ephemeralReminder().isEmpty())
    }

    @Test
    fun `settleOnRunCompleted marks steps completed after substantive work`() = runBlocking {
        var clock = 1_000L
        val repo = InMemoryPlanRepo()
        repo.savePlan(AgentPlanEntity("s1", "修复群表", sampleSteps(), "active", updatedAt = clock))
        val steward = ActivePlanSteward(repo, now = { clock })
        val monitor = steward.beginRun("s1", runStartedAt = 500L)

        monitor.onToolRoundCompleted(1)
        monitor.onToolRoundCompleted(2)
        clock = 5_000L
        monitor.settleOnRunCompleted(RunMode.BUILD.id, "全部完成，已构建并安装 APK。")

        val updated = repo.getActivePlan("s1")!!
        assertEquals("active", updated.status)
        assertEquals(3, ActivePlanMutator.summarize(updated.stepsJson).completed)
    }

    @Test
    fun `settleOnRunCompleted skips plan mode, unfinished handoff, and insufficient work`() = runBlocking {
        val repo = InMemoryPlanRepo()
        val steward = ActivePlanSteward(repo, now = { 2_000L })

        // Plan mode
        repo.savePlan(AgentPlanEntity("s-plan", "规划", sampleSteps(), "active", updatedAt = 1_000L))
        val mPlan = steward.beginRun("s-plan", 500L)
        mPlan.onToolRoundCompleted(1); mPlan.onToolRoundCompleted(1)
        mPlan.settleOnRunCompleted(RunMode.PLAN.id, "已完成分析。")
        assertEquals(0, ActivePlanMutator.summarize(repo.getActivePlan("s-plan")!!.stepsJson).completed)

        // Unfinished handoff / question
        repo.savePlan(AgentPlanEntity("s-ask", "修复", sampleSteps(), "active", updatedAt = 1_000L))
        val mAsk = steward.beginRun("s-ask", 500L)
        mAsk.onToolRoundCompleted(1); mAsk.onToolRoundCompleted(1)
        mAsk.settleOnRunCompleted(RunMode.BUILD.id, "修复尚未完成，是否继续？")
        assertEquals(0, ActivePlanMutator.summarize(repo.getActivePlan("s-ask")!!.stepsJson).completed)

        // Insufficient work (0 tool rounds)
        repo.savePlan(AgentPlanEntity("s-nowork", "修复", sampleSteps(), "active", updatedAt = 100L))
        val mNoWork = steward.beginRun("s-nowork", 500L)
        mNoWork.settleOnRunCompleted(RunMode.BUILD.id, "好的。")
        assertEquals(0, ActivePlanMutator.summarize(repo.getActivePlan("s-nowork")!!.stepsJson).completed)
    }

    @Test
    fun `archiveCompletedPlanOnNewTurn archives only all-done plans`() = runBlocking {
        val repo = InMemoryPlanRepo()
        val steward = ActivePlanSteward(repo, now = { 9_000L })
        repo.savePlan(AgentPlanEntity("done", "完成任务", ActivePlanMutator.markAllCompleted(sampleSteps()), "active", 1L))
        repo.savePlan(AgentPlanEntity("todo", "未完成任务", sampleSteps(), "active", 1L))

        steward.archiveCompletedPlanOnNewTurn("done")
        steward.archiveCompletedPlanOnNewTurn("todo")

        assertEquals("completed", repo.getPlanBySession("done")?.status)
        assertEquals("active", repo.getPlanBySession("todo")?.status)
    }

    private class InMemoryPlanRepo : AgentContextRepository {
        private val plans = ConcurrentHashMap<String, AgentPlanEntity>()
        override suspend fun saveMemory(memory: AgentMemoryEntity) = Unit
        override suspend fun getMemoryById(id: String): AgentMemoryEntity? = null
        override suspend fun getMemoryByKey(key: String, scope: String, ownerId: String): AgentMemoryEntity? = null
        override suspend fun getMemoryBySubjectKey(subjectKey: String, scope: String, ownerId: String): AgentMemoryEntity? = null
        override suspend fun getMemoriesForContext(projectOwnerId: String, sessionId: String, limit: Int) = emptyList<AgentMemoryEntity>()
        override suspend fun countMemories(scope: String, ownerId: String) = 0
        override fun observeAllMemories(): Flow<List<AgentMemoryEntity>> = flowOf(emptyList())
        override suspend fun searchMemories(query: String, projectOwnerId: String, sessionId: String, limit: Int) = emptyList<AgentMemoryEntity>()
        override suspend fun getPinnedMemories(projectOwnerId: String, sessionId: String) = emptyList<AgentMemoryEntity>()
        override suspend fun getFreshMemories(projectOwnerId: String, sessionId: String, pinned: Boolean, now: Long, limit: Int) = emptyList<AgentMemoryEntity>()
        override suspend fun touchMemory(id: String, now: Long) = Unit
        override suspend fun deleteMemoryById(id: String) = Unit
        override suspend fun deleteMemoryByKey(key: String, scope: String, ownerId: String) = Unit
        override suspend fun savePlan(plan: AgentPlanEntity) { plans[plan.sessionId] = plan }
        override suspend fun getPlanBySession(sessionId: String): AgentPlanEntity? = plans[sessionId]
        override suspend fun getActivePlan(sessionId: String): AgentPlanEntity? = plans[sessionId]?.takeIf { it.status == "active" }
        override fun observeActivePlan(sessionId: String): Flow<AgentPlanEntity?> = flowOf(plans[sessionId]?.takeIf { it.status == "active" })
        override suspend fun deletePlanBySession(sessionId: String) { plans.remove(sessionId) }
        override suspend fun saveScratchpad(scratchpad: AgentScratchpadEntity) = Unit
        override suspend fun getScratchpad(sessionId: String, key: String): AgentScratchpadEntity? = null
        override suspend fun listScratchpads(sessionId: String) = emptyList<AgentScratchpadEntity>()
        override suspend fun deleteScratchpad(sessionId: String, key: String) = Unit
        override suspend fun clearScratchpads(sessionId: String) = Unit
    }
}
