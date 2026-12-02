package top.wkbin.taixu.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 工作区文件登记表：由文件写入/下载/构建观察等工具自动落库。 */
@Entity(
    tableName = "workspace_file_registry",
    primaryKeys = ["workspace", "relativePath"],
    indices = [
        Index(value = ["workspace"]),
        Index(value = ["sessionId"]),
        Index(value = ["workspace", "category"]),
    ],
)
data class WorkspaceFileRegistryEntity(
    val workspace: String,
    val relativePath: String,
    val sessionId: String,
    val originTool: String,
    val category: String,
    val lifecycle: String,
    val purpose: String = "",
    val deletable: Boolean = false,
    val rebuildable: Boolean = false,
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val createdAt: Long,
    val lastTouchedAt: Long,
)

/** 工作区清理执行日志表：记录每次清理释放量、回收站批次与结果摘要。 */
@Entity(
    tableName = "workspace_cleanup_logs",
    indices = [
        Index(value = ["workspace", "executedAt"]),
    ],
)
data class WorkspaceCleanupLogEntity(
    @PrimaryKey val id: String,
    val planId: String,
    val workspace: String,
    val triggeredBySessionId: String? = null,
    val executedAt: Long,
    val mode: String,
    val deletedCount: Int,
    val releasedBytes: Long,
    val trashedCount: Int,
    val trashedBytes: Long,
    val skippedCount: Int,
    val failedCount: Int,
    val trashBatchId: String? = null,
    val summary: String = "",
)
