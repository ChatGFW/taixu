package top.wkbin.taixu.harness

import kotlinx.coroutines.CancellationException
import top.wkbin.taixu.core.database.repository.WorkspaceFileRegistryRepository
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceFileLifecycle
import top.wkbin.taixu.core.model.WorkspaceFileRecord
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine

/**
 * 工作区文件自动登记器：由 write/edit/download/构建观察在宿主侧静默调用，
 * 不要求模型填写任何必填字段；登记失败绝不阻断工具执行。
 */
class WorkspaceFileRegistrar(
    private val registry: WorkspaceFileRegistryRepository? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Classification(
        val category: WorkspaceFileCategory,
        val lifecycle: WorkspaceFileLifecycle,
        val deletable: Boolean,
        val rebuildable: Boolean,
    )

    suspend fun recordWrite(
        workspace: String,
        path: String,
        sessionId: String,
        originTool: String,
        lifecycleHint: String? = null,
        purpose: String = "",
        sha256: String? = null,
        sizeBytes: Long = 0L,
    ) {
        val relative = normalize(workspace, path) ?: return
        record(workspace, relative, sessionId, originTool, classify(relative, lifecycleHint), purpose, sha256, sizeBytes)
    }

    suspend fun recordArtifact(
        workspace: String,
        path: String,
        sessionId: String,
        originTool: String,
        category: WorkspaceFileCategory,
        purpose: String = "",
        sha256: String? = null,
        sizeBytes: Long = 0L,
    ) {
        val relative = normalize(workspace, path) ?: return
        val lifecycle = if (category == WorkspaceFileCategory.TEMP) WorkspaceFileLifecycle.TEMP else WorkspaceFileLifecycle.CACHE
        record(
            workspace, relative, sessionId, originTool,
            Classification(category, lifecycle, deletable = true, rebuildable = true),
            purpose, sha256, sizeBytes,
        )
    }

    private suspend fun record(
        workspace: String,
        relative: String,
        sessionId: String,
        originTool: String,
        classification: Classification,
        purpose: String,
        sha256: String?,
        sizeBytes: Long,
    ) {
        val repository = registry ?: return
        val now = clock()
        try {
            repository.upsert(
                WorkspaceFileRecord(
                    workspace = WorkspaceCleanupEngine.normalizeWorkspace(workspace),
                    relativePath = relative,
                    sessionId = sessionId,
                    originTool = originTool,
                    category = classification.category,
                    lifecycle = classification.lifecycle,
                    purpose = purpose.trim().take(MAX_PURPOSE_CHARS),
                    deletable = classification.deletable,
                    rebuildable = classification.rebuildable,
                    sha256 = sha256,
                    sizeBytes = sizeBytes.coerceAtLeast(0L),
                    createdAt = now,
                    lastTouchedAt = now,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 登记是旁路记账：失败只会让文件按“未登记默认保留”处理，不影响工具结果。
        }
    }

    private fun normalize(workspace: String, path: String): String? {
        var relative = WorkspaceCleanupEngine.normalizeRelativePath(path)
        val logical = WorkspaceCleanupEngine.normalizeWorkspace(workspace)
        relative = relative.removePrefix("workspace/")
        if (logical != "default") relative = relative.removePrefix("$logical/")
        if (relative.isBlank() || relative.split('/').any { it == ".." }) return null
        return relative
    }

    private fun classify(relative: String, lifecycleHint: String?): Classification {
        if (WorkspaceCleanupEngine.isManagedTempPath(relative)) {
            return Classification(WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP, deletable = true, rebuildable = true)
        }
        val inferred = inferByName(relative)
        return when (lifecycleHint?.trim()?.lowercase()) {
            "temp" -> Classification(WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP, deletable = true, rebuildable = true)
            "cache" -> Classification(WorkspaceFileCategory.CACHE, WorkspaceFileLifecycle.CACHE, deletable = true, rebuildable = true)
            "permanent" -> inferred.copy(lifecycle = WorkspaceFileLifecycle.PERMANENT, deletable = false, rebuildable = false)
            else -> inferred
        }
    }

    private fun inferByName(relative: String): Classification {
        val name = relative.substringAfterLast('/').lowercase()
        val ext = name.substringAfterLast('.', "")
        return when {
            ext == "log" || LOG_ROTATED.matches(name) ->
                Classification(WorkspaceFileCategory.LOG, WorkspaceFileLifecycle.CACHE, deletable = true, rebuildable = true)
            ext == "tmp" || ext == "bak" ->
                Classification(WorkspaceFileCategory.TEMP, WorkspaceFileLifecycle.TEMP, deletable = true, rebuildable = true)
            ext in CONFIG_EXTENSIONS || name.startsWith(".env") ->
                Classification(WorkspaceFileCategory.CONFIG, WorkspaceFileLifecycle.PERMANENT, deletable = false, rebuildable = false)
            ext in SOURCE_EXTENSIONS ->
                Classification(WorkspaceFileCategory.SOURCE, WorkspaceFileLifecycle.PERMANENT, deletable = false, rebuildable = false)
            else ->
                Classification(WorkspaceFileCategory.USER_FILE, WorkspaceFileLifecycle.PERMANENT, deletable = false, rebuildable = false)
        }
    }

    private companion object {
        const val MAX_PURPOSE_CHARS = 200
        val LOG_ROTATED = Regex(".*\\.log\\.[0-9]+(?:\\.gz)?")
        val CONFIG_EXTENSIONS = setOf("json", "yaml", "yml", "toml", "properties", "gradle", "kts", "xml", "env")
        val SOURCE_EXTENSIONS = setOf(
            "kt", "java", "py", "js", "ts", "tsx", "c", "cpp", "h", "rs", "go", "dart", "sh", "md", "sql",
        )
    }
}
