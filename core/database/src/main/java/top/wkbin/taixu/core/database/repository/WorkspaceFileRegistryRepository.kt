package top.wkbin.taixu.core.database.repository

import top.wkbin.taixu.core.database.WorkspaceCleanupLogEntity
import top.wkbin.taixu.core.database.WorkspaceFileRegistryDao
import top.wkbin.taixu.core.database.WorkspaceFileRegistryEntity
import top.wkbin.taixu.core.model.WorkspaceCleanupLogEntry
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceFileLifecycle
import top.wkbin.taixu.core.model.WorkspaceFileRecord

/** 工作区文件登记表与清理日志仓储契约（供 runtime / harness / feature 使用，不直触 DAO）。 */
interface WorkspaceFileRegistryRepository {
    suspend fun upsert(record: WorkspaceFileRecord)
    suspend fun get(workspace: String, relativePath: String): WorkspaceFileRecord?
    suspend fun listByWorkspace(workspace: String): List<WorkspaceFileRecord>
    suspend fun listBySession(sessionId: String): List<WorkspaceFileRecord>
    suspend fun deletePaths(workspace: String, relativePaths: List<String>)
    suspend fun deleteByWorkspace(workspace: String)
    suspend fun recordCleanupLog(entry: WorkspaceCleanupLogEntry)
    suspend fun listRecentCleanupLogs(workspace: String, limit: Int = 20): List<WorkspaceCleanupLogEntry>
}

class RoomWorkspaceFileRegistryRepository(
    private val dao: WorkspaceFileRegistryDao,
) : WorkspaceFileRegistryRepository {
    override suspend fun upsert(record: WorkspaceFileRecord) {
        val existing = dao.get(record.workspace, record.relativePath)
        dao.upsert(
            WorkspaceFileRegistryEntity(
                workspace = record.workspace,
                relativePath = record.relativePath,
                sessionId = record.sessionId,
                originTool = record.originTool,
                category = record.category.name,
                lifecycle = record.lifecycle.name,
                purpose = record.purpose.ifBlank { existing?.purpose.orEmpty() },
                deletable = record.deletable,
                rebuildable = record.rebuildable,
                sha256 = record.sha256 ?: existing?.sha256,
                sizeBytes = record.sizeBytes,
                createdAt = existing?.createdAt ?: record.createdAt,
                lastTouchedAt = record.lastTouchedAt,
            ),
        )
    }

    override suspend fun get(workspace: String, relativePath: String): WorkspaceFileRecord? =
        dao.get(workspace, relativePath)?.toModel()

    override suspend fun listByWorkspace(workspace: String): List<WorkspaceFileRecord> =
        dao.listByWorkspace(workspace).map { it.toModel() }

    override suspend fun listBySession(sessionId: String): List<WorkspaceFileRecord> =
        dao.listBySession(sessionId).map { it.toModel() }

    override suspend fun deletePaths(workspace: String, relativePaths: List<String>) {
        if (relativePaths.isEmpty()) return
        relativePaths.chunked(200).forEach { chunk -> dao.deletePaths(workspace, chunk) }
    }

    override suspend fun deleteByWorkspace(workspace: String) = dao.deleteByWorkspace(workspace)

    override suspend fun recordCleanupLog(entry: WorkspaceCleanupLogEntry) {
        dao.insertLog(
            WorkspaceCleanupLogEntity(
                id = entry.id,
                planId = entry.planId,
                workspace = entry.workspace,
                triggeredBySessionId = entry.triggeredBySessionId,
                executedAt = entry.executedAt,
                mode = entry.mode.name,
                deletedCount = entry.deletedCount,
                releasedBytes = entry.releasedBytes,
                trashedCount = entry.trashedCount,
                trashedBytes = entry.trashedBytes,
                skippedCount = entry.skippedCount,
                failedCount = entry.failedCount,
                trashBatchId = entry.trashBatchId,
                summary = entry.summary,
            ),
        )
    }

    override suspend fun listRecentCleanupLogs(workspace: String, limit: Int): List<WorkspaceCleanupLogEntry> =
        dao.listRecentLogs(workspace, limit.coerceIn(1, 100)).map { it.toModel() }

    private fun WorkspaceFileRegistryEntity.toModel() = WorkspaceFileRecord(
        workspace = workspace,
        relativePath = relativePath,
        sessionId = sessionId,
        originTool = originTool,
        category = runCatching { WorkspaceFileCategory.valueOf(category) }.getOrDefault(WorkspaceFileCategory.USER_FILE),
        lifecycle = runCatching { WorkspaceFileLifecycle.valueOf(lifecycle) }.getOrDefault(WorkspaceFileLifecycle.PERMANENT),
        purpose = purpose,
        deletable = deletable,
        rebuildable = rebuildable,
        sha256 = sha256,
        sizeBytes = sizeBytes,
        createdAt = createdAt,
        lastTouchedAt = lastTouchedAt,
    )

    private fun WorkspaceCleanupLogEntity.toModel() = WorkspaceCleanupLogEntry(
        id = id,
        planId = planId,
        workspace = workspace,
        triggeredBySessionId = triggeredBySessionId,
        executedAt = executedAt,
        mode = runCatching { WorkspaceDeletionMode.valueOf(mode) }.getOrDefault(WorkspaceDeletionMode.TRASH),
        deletedCount = deletedCount,
        releasedBytes = releasedBytes,
        trashedCount = trashedCount,
        trashedBytes = trashedBytes,
        skippedCount = skippedCount,
        failedCount = failedCount,
        trashBatchId = trashBatchId,
        summary = summary,
    )
}
