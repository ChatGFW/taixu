package top.wkbin.taixu.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface WorkspaceFileRegistryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WorkspaceFileRegistryEntity)

    @Query("SELECT * FROM workspace_file_registry WHERE workspace = :workspace AND relativePath = :relativePath LIMIT 1")
    suspend fun get(workspace: String, relativePath: String): WorkspaceFileRegistryEntity?

    @Query("SELECT * FROM workspace_file_registry WHERE workspace = :workspace ORDER BY lastTouchedAt DESC")
    suspend fun listByWorkspace(workspace: String): List<WorkspaceFileRegistryEntity>

    @Query("SELECT * FROM workspace_file_registry WHERE sessionId = :sessionId ORDER BY lastTouchedAt DESC")
    suspend fun listBySession(sessionId: String): List<WorkspaceFileRegistryEntity>

    @Query("DELETE FROM workspace_file_registry WHERE workspace = :workspace AND relativePath IN (:relativePaths)")
    suspend fun deletePaths(workspace: String, relativePaths: List<String>)

    @Query("DELETE FROM workspace_file_registry WHERE workspace = :workspace")
    suspend fun deleteByWorkspace(workspace: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(entity: WorkspaceCleanupLogEntity)

    @Query("SELECT * FROM workspace_cleanup_logs WHERE workspace = :workspace ORDER BY executedAt DESC LIMIT :limit")
    suspend fun listRecentLogs(workspace: String, limit: Int = 20): List<WorkspaceCleanupLogEntity>
}
