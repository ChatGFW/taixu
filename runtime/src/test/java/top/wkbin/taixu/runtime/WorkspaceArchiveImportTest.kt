package top.wkbin.taixu.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.database.WorkspaceEntity
import top.wkbin.taixu.core.database.WorkspaceRepository
import top.wkbin.taixu.runtime.rootfs.RootfsValidator
import top.wkbin.taixu.template.ProjectTemplateEngine

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkspaceArchiveImportTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var pathManager: RuntimePathManager
    private lateinit var workspaceDao: FakeWorkspaceRepository
    private lateinit var manager: WorkspaceManager

    @Before
    fun setUp() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val context: Context = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getApplicationInfo(): ApplicationInfo = baseContext.applicationInfo.apply {
                nativeLibraryDir = File(baseContext.filesDir, "lib").apply { mkdirs() }.absolutePath
            }
        }
        pathManager = RuntimePathManager(context, RootfsValidator(ElfInspector()))
        SafeReset.clean(pathManager.workspaceDir)
        pathManager.workspaceDir.mkdirs()
        workspaceDao = FakeWorkspaceRepository()
        manager = WorkspaceManager(
            context = context,
            pathManager = pathManager,
            workspaceDao = workspaceDao,
            fileService = WorkspaceFileService(pathManager, workspaceDao),
            linuxRuntime = lazy { error("Linux runtime unavailable") },
            projectTemplateEngine = ProjectTemplateEngine(context),
        )
    }

    @Test
    fun importProjectArchivePersistsNestedProjectAndRecoversAfterStaleRecord() = runBlocking {
        workspaceDao.upsert(
            WorkspaceEntity("my-app", File(pathManager.workspaceDir, "old/my-app").absolutePath, 100L),
        )
        val zipFile = temporaryFolder.newFile("my-app.zip").apply {
            writeBytes(zipOf("wrapper/settings.gradle.kts" to "rootProject.name = \"my-app\""))
        }
        val progressEvents = mutableListOf<Pair<Int, Long>>()

        val result = manager.importProjectArchive(
            name = "my-app",
            directoryPath = "projects/my-app",
            projectType = ProjectType.ANDROID,
            source = ProjectArchiveSource(Uri.fromFile(zipFile).toString(), "my-app.zip"),
            onProgress = { entries, bytes -> progressEvents += entries to bytes },
        )

        assertTrue(result.toString(), result.isSuccess)
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(listOf("my-app"), manager.observeProjects().first().map { it.name })
        assertEquals(listOf("my-app"), manager.listProjects().map { it.name })
        assertTrue(File(pathManager.workspaceDir, "projects/my-app/.taixu-project.properties").readText().contains("name=my-app"))
    }

    @Test
    fun importProjectArchiveCancellationPropagatesAndCleansUpDirectory() = runBlocking {
        val entries = (1..32).map { index -> "dir/file-$index.txt" to "payload-$index" }
        val zipFile = temporaryFolder.newFile("large.zip").apply {
            writeBytes(zipOf(*entries.toTypedArray()))
        }
        var thrown: Throwable? = null
        lateinit var importJob: Job
        importJob = launch {
            try {
                manager.importProjectArchive(
                    name = "cancelled-proj",
                    directoryPath = "projects/cancelled-proj",
                    projectType = ProjectType.GENERAL,
                    source = ProjectArchiveSource(Uri.fromFile(zipFile).toString(), "large.zip"),
                    onProgress = { _, _ -> importJob.cancel() },
                )
            } catch (t: Throwable) {
                thrown = t
            }
        }
        importJob.join()

        assertTrue(thrown is CancellationException)
        assertFalse(File(pathManager.workspaceDir, "projects/cancelled-proj").exists())
        assertTrue(workspaceDao.findByName("cancelled-proj") == null)
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private object SafeReset {
        fun clean(dir: File) {
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    private class FakeWorkspaceRepository : WorkspaceRepository {
        private val items = mutableListOf<WorkspaceEntity>()
        private val flow = MutableStateFlow<List<WorkspaceEntity>>(emptyList())

        override fun observeAll(): Flow<List<WorkspaceEntity>> = flow
        override suspend fun listAll(): List<WorkspaceEntity> = items.toList()
        override suspend fun findByName(name: String): WorkspaceEntity? = items.firstOrNull { it.name == name }
        override suspend fun upsert(workspace: WorkspaceEntity) {
            items.removeAll { it.name == workspace.name }
            items.add(workspace)
            flow.value = items.toList()
        }
        override suspend fun delete(name: String) {
            items.removeAll { it.name == name }
            flow.value = items.toList()
        }
    }
}
