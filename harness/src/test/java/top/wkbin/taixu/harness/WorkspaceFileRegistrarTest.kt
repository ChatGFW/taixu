package top.wkbin.taixu.harness

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.core.database.repository.WorkspaceFileRegistryRepository
import top.wkbin.taixu.core.model.WorkspaceCleanupLogEntry
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceFileLifecycle
import top.wkbin.taixu.core.model.WorkspaceFileRecord

internal class InMemoryWorkspaceFileRegistry(private val failWrites: Boolean = false) : WorkspaceFileRegistryRepository {
    val records = linkedMapOf<Pair<String, String>, WorkspaceFileRecord>()
    val logs = mutableListOf<WorkspaceCleanupLogEntry>()
    override suspend fun upsert(record: WorkspaceFileRecord) {
        if (failWrites) error("db down")
        records[record.workspace to record.relativePath] = record
    }
    override suspend fun get(workspace: String, relativePath: String) = records[workspace to relativePath]
    override suspend fun listByWorkspace(workspace: String) = records.values.filter { it.workspace == workspace }
    override suspend fun listBySession(sessionId: String) = records.values.filter { it.sessionId == sessionId }
    override suspend fun deletePaths(workspace: String, relativePaths: List<String>) { relativePaths.forEach { records.remove(workspace to it) } }
    override suspend fun deleteByWorkspace(workspace: String) { records.keys.removeAll { it.first == workspace } }
    override suspend fun recordCleanupLog(entry: WorkspaceCleanupLogEntry) { logs.add(0, entry) }
    override suspend fun listRecentCleanupLogs(workspace: String, limit: Int) = logs.filter { it.workspace == workspace }.take(limit)
}

class WorkspaceFileRegistrarTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun backend(registry: InMemoryWorkspaceFileRegistry): WorkspaceToolBackend {
        val root = temporaryFolder.newFolder("workspace")
        return WorkspaceToolBackend(
            operationsFor = { WorkspaceFileAccess(root) },
            fileRegistrar = WorkspaceFileRegistrar(registry),
        )
    }

    private fun write(path: String, extra: Map<String, String> = emptyMap()) = WorkspaceToolRequest(
        tool = HarnessTool.WRITE,
        args = buildJsonObject {
            put("path", JsonPrimitive(path))
            put("content", JsonPrimitive("hello"))
            extra.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
        },
        sessionId = "s1",
        workspace = "",
    )

    @Test
    fun sourceWritesAreRegisteredAsPermanentAndNotDeletable() = runBlocking {
        val registry = InMemoryWorkspaceFileRegistry()
        assertTrue(backend(registry).execute(write("src/Main.kt")).success)
        val record = registry.records.values.single()
        assertEquals("src/Main.kt", record.relativePath)
        assertEquals("s1", record.sessionId)
        assertEquals("write", record.originTool)
        assertEquals(WorkspaceFileCategory.SOURCE, record.category)
        assertEquals(WorkspaceFileLifecycle.PERMANENT, record.lifecycle)
        assertFalse(record.deletable)
    }

    @Test
    fun lifecycleHintAndPurposeAreHonoured() = runBlocking {
        val registry = InMemoryWorkspaceFileRegistry()
        backend(registry).execute(write("scripts/probe.py", mapOf("lifecycle" to "temp", "purpose" to "一次性探测")))
        val record = registry.records.values.single()
        assertEquals(WorkspaceFileCategory.TEMP, record.category)
        assertTrue(record.deletable)
        assertTrue(record.rebuildable)
        assertEquals("一次性探测", record.purpose)
    }

    @Test
    fun managedTempDirectoryIsTemporaryWithoutHints() = runBlocking {
        val registry = InMemoryWorkspaceFileRegistry()
        backend(registry).execute(write(".taixu-tmp/out.json"))
        assertEquals(WorkspaceFileCategory.TEMP, registry.records.values.single().category)
    }

    @Test
    fun registryFailureNeverBreaksTheWrite() = runBlocking {
        val outcome = backend(InMemoryWorkspaceFileRegistry(failWrites = true)).execute(write("a.txt"))
        assertTrue(outcome.success)
    }

    @Test
    fun pathTraversalIsNotRegistered() = runBlocking {
        val registry = InMemoryWorkspaceFileRegistry()
        WorkspaceFileRegistrar(registry).recordArtifact("", "../escape.apk", "s", "download", WorkspaceFileCategory.DOWNLOAD)
        assertTrue(registry.records.isEmpty())
    }
}
