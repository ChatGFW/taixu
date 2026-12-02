package top.wkbin.taixu.runtime.cleanup

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.database.repository.WorkspaceFileRegistryRepository
import top.wkbin.taixu.core.model.WorkspaceCleanupLogEntry
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceFileLifecycle
import top.wkbin.taixu.core.model.WorkspaceFileRecord

internal class FakeWorkspaceFileRegistry : WorkspaceFileRegistryRepository {
    val records = linkedMapOf<Pair<String, String>, WorkspaceFileRecord>()
    val logs = mutableListOf<WorkspaceCleanupLogEntry>()
    override suspend fun upsert(record: WorkspaceFileRecord) { records[record.workspace to record.relativePath] = record }
    override suspend fun get(workspace: String, relativePath: String) = records[workspace to relativePath]
    override suspend fun listByWorkspace(workspace: String) = records.values.filter { it.workspace == workspace }
    override suspend fun listBySession(sessionId: String) = records.values.filter { it.sessionId == sessionId }
    override suspend fun deletePaths(workspace: String, relativePaths: List<String>) { relativePaths.forEach { records.remove(workspace to it) } }
    override suspend fun deleteByWorkspace(workspace: String) { records.keys.removeAll { it.first == workspace } }
    override suspend fun recordCleanupLog(entry: WorkspaceCleanupLogEntry) { logs.add(0, entry) }
    override suspend fun listRecentCleanupLogs(workspace: String, limit: Int) = logs.filter { it.workspace == workspace }.take(limit)
}

class WorkspaceCleanupEngineTest {
    private lateinit var root: File
    private lateinit var registry: FakeWorkspaceFileRegistry
    private var gitProtected = emptySet<String>()
    private lateinit var engine: WorkspaceCleanupEngine

    @Before
    fun setup() {
        root = Files.createTempDirectory("ws-cleanup").toFile()
        registry = FakeWorkspaceFileRegistry()
        engine = WorkspaceCleanupEngine(
            registry = registry,
            workspaceRootFor = { root },
            gitProtectedPathsFor = { gitProtected },
        )
    }

    private fun file(path: String, bytes: Int = 10): File =
        File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes) { 1 }) }

    private suspend fun register(
        path: String,
        category: WorkspaceFileCategory,
        lifecycle: WorkspaceFileLifecycle,
        session: String = "old",
        deletable: Boolean = true,
        rebuildable: Boolean = true,
    ) = registry.upsert(
        WorkspaceFileRecord("proj", path, session, "write", category, lifecycle, "p", deletable, rebuildable, null, 0, 1, 1),
    )

    private fun tierOf(plan: top.wkbin.taixu.core.model.WorkspaceCleanupPlan, path: String) =
        plan.items.single { it.relativePath == path }.tier

    @Test
    fun unregisteredFilesAreProtectedAndApplyRefusesThem() = runBlocking {
        file("notes/user.bin")
        val plan = engine.generatePlan("proj")
        assertEquals(WorkspaceCleanupTier.PROTECTED, tierOf(plan, "notes/user.bin"))
        assertEquals(1, plan.unregisteredCount)
        val result = engine.applyPlan(plan.planId, selectedPaths = setOf("notes/user.bin"))
        assertTrue(result is AppResult.Failure)
        assertTrue(File(root, "notes/user.bin").exists())
    }

    @Test
    fun managedTempActiveSessionSensitiveAndGitRulesClassify() = runBlocking {
        file(".taixu-tmp/scratch.sh")
        file("tmp/active.tmp"); register("tmp/active.tmp", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP, session = "live")
        file("app/.env"); register("app/.env", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        file("keys/release.key"); register("keys/release.key", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        file("tracked.tmp"); register("tracked.tmp", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        file("src/Main.kt"); register("src/Main.kt", WorkspaceFileCategory.SOURCE, WorkspaceFileLifecycle.PERMANENT, deletable = false)
        gitProtected = setOf("tracked.tmp")
        val plan = engine.generatePlan("proj", activeSessionIds = setOf("live"))
        assertEquals(WorkspaceCleanupTier.LOW_RISK, tierOf(plan, ".taixu-tmp/scratch.sh"))
        listOf("tmp/active.tmp", "app/.env", "keys/release.key", "tracked.tmp", "src/Main.kt").forEach {
            assertEquals(it, WorkspaceCleanupTier.PROTECTED, tierOf(plan, it))
        }
    }

    @Test
    fun trashMoveCanBeRestoredWithoutOverwritingNewFiles() = runBlocking {
        file("out/a.tmp"); register("out/a.tmp", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        file("out/b.tmp"); register("out/b.tmp", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        val plan = engine.generatePlan("proj")
        val log = (engine.applyPlan(plan.planId) as AppResult.Success).data
        assertEquals(2, log.trashedCount)
        assertFalse(File(root, "out/a.tmp").exists())
        assertTrue(registry.records.isEmpty())
        assertNotNull(log.trashBatchId)
        val batchId = log.trashBatchId!!
        File(root, "out/b.tmp").writeText("new content")
        val restored = (engine.restoreTrashBatch("proj", batchId) as AppResult.Success).data
        assertEquals(1, restored.restoredCount)
        assertEquals(1, restored.skippedCount)
        assertTrue(File(root, "out/a.tmp").exists())
        assertEquals("new content", File(root, "out/b.tmp").readText())
        assertEquals(1, engine.listTrashBatches("proj").single().entries.size)
        val purged = (engine.purgeTrash("proj") as AppResult.Success).data
        assertEquals(1, purged.purgedBatches)
        assertTrue(engine.listTrashBatches("proj").isEmpty())
    }

    @Test
    fun largeRebuildableArtifactRecommendsDirectDeletion() = runBlocking {
        val big = File(root, "build/app.apk").apply { parentFile.mkdirs() }
        java.io.RandomAccessFile(big, "rw").use { it.setLength(WorkspaceCleanupEngine.DIRECT_DELETE_THRESHOLD_BYTES) }
        register("build/app.apk", WorkspaceFileCategory.BUILD_ARTIFACT, WorkspaceFileLifecycle.CACHE)
        val plan = engine.generatePlan("proj")
        val item = plan.items.single { it.relativePath == "build/app.apk" }
        assertEquals(WorkspaceCleanupTier.RECOMMENDED, item.tier)
        assertEquals(WorkspaceDeletionMode.DIRECT, item.recommendedMode)
        val log = (engine.applyPlan(plan.planId, includeTiers = setOf(WorkspaceCleanupTier.RECOMMENDED)) as AppResult.Success).data
        assertEquals(1, log.deletedCount)
        assertEquals(WorkspaceCleanupEngine.DIRECT_DELETE_THRESHOLD_BYTES, log.releasedBytes)
        assertFalse(big.exists())
    }

    @Test
    fun filesChangedAfterPlanningAreSkipped() = runBlocking {
        val f = file("x.tmp"); register("x.tmp", WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP)
        val plan = engine.generatePlan("proj")
        f.writeBytes(ByteArray(99))
        val log = (engine.applyPlan(plan.planId) as AppResult.Success).data
        assertEquals(1, log.skippedCount)
        assertTrue(f.exists())
    }

    @Test
    fun cleanupLogIsVisibleToLaterInventory() = runBlocking {
        file(".taixu-tmp/a.txt")
        file("keep.bin")
        val plan = engine.generatePlan("proj")
        engine.applyPlan(plan.planId)
        val inventory = engine.inspectInventory("proj")
        assertEquals(1, inventory.recentLogs.size)
        assertEquals(1, inventory.unregisteredCount)
        assertEquals(1, inventory.trashBatchCount)
    }
}
