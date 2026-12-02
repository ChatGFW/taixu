package top.wkbin.taixu.core.model

import kotlinx.serialization.Serializable

/** 工作区文件语义分类，用于清理分级与保护判断。 */
@Serializable
enum class WorkspaceFileCategory {
    SOURCE,
    CONFIG,
    TEMP,
    CACHE,
    LOG,
    BUILD_ARTIFACT,
    DOWNLOAD,
    SCREENSHOT,
    USER_FILE,
}

/** 文件生命周期提示；写入工具可省略，由宿主按路径与来源工具推断。 */
@Serializable
enum class WorkspaceFileLifecycle {
    PERMANENT,
    TEMP,
    CACHE,
}

/** 清理分级：未登记、源码、密钥与活跃会话文件固定落入 PROTECTED。 */
@Serializable
enum class WorkspaceCleanupTier {
    LOW_RISK,
    RECOMMENDED,
    REVIEW_ONLY,
    PROTECTED,
}

/** 清理执行模式：默认进同分区回收站，超大可重建缓存支持直接释放空间。 */
@Serializable
enum class WorkspaceDeletionMode {
    TRASH,
    DIRECT,
}

/** 工作区文件创建/修改登记记录。 */
@Serializable
data class WorkspaceFileRecord(
    val workspace: String,
    val relativePath: String,
    val sessionId: String,
    val originTool: String,
    val category: WorkspaceFileCategory,
    val lifecycle: WorkspaceFileLifecycle,
    val purpose: String = "",
    val deletable: Boolean = false,
    val rebuildable: Boolean = false,
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val createdAt: Long,
    val lastTouchedAt: Long,
)

/** 清理计划中的单文件条目。 */
@Serializable
data class WorkspaceCleanupItem(
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedAt: Long,
    val tier: WorkspaceCleanupTier,
    val category: WorkspaceFileCategory,
    val registered: Boolean,
    val sessionId: String? = null,
    val originTool: String? = null,
    val purpose: String = "",
    val rebuildable: Boolean = false,
    val protectedReason: String? = null,
    val recommendedMode: WorkspaceDeletionMode = WorkspaceDeletionMode.TRASH,
    val recoveryHint: String = "",
)

/** 一次工作区清理扫描生成的只读计划。 */
@Serializable
data class WorkspaceCleanupPlan(
    val planId: String,
    val workspace: String,
    val createdAt: Long,
    val items: List<WorkspaceCleanupItem>,
    val unregisteredCount: Int = 0,
    val unregisteredBytes: Long = 0L,
    val warnings: List<String> = emptyList(),
) {
    val lowRiskBytes: Long
        get() = items.filter { it.tier == WorkspaceCleanupTier.LOW_RISK }.sumOf { it.sizeBytes }
    val recommendedBytes: Long
        get() = items.filter { it.tier == WorkspaceCleanupTier.RECOMMENDED }.sumOf { it.sizeBytes }
    val reviewOnlyBytes: Long
        get() = items.filter { it.tier == WorkspaceCleanupTier.REVIEW_ONLY }.sumOf { it.sizeBytes }
    val protectedBytes: Long
        get() = items.filter { it.tier == WorkspaceCleanupTier.PROTECTED }.sumOf { it.sizeBytes }
}

/** 清理执行日志，供审计与新会话清理前参考。 */
@Serializable
data class WorkspaceCleanupLogEntry(
    val id: String,
    val planId: String,
    val workspace: String,
    val triggeredBySessionId: String? = null,
    val executedAt: Long,
    val mode: WorkspaceDeletionMode,
    val deletedCount: Int,
    val releasedBytes: Long,
    val trashedCount: Int,
    val trashedBytes: Long,
    val skippedCount: Int,
    val failedCount: Int,
    val trashBatchId: String? = null,
    val summary: String = "",
)

/** 回收站单文件清单条目。 */
@Serializable
data class WorkspaceTrashEntry(
    val relativePath: String,
    val trashFileName: String,
    val sizeBytes: Long,
    val originalModifiedAt: Long,
)

/** 同分区回收站批次，支持按批次撤销或清空。 */
@Serializable
data class WorkspaceTrashBatch(
    val batchId: String,
    val planId: String,
    val workspace: String,
    val createdAt: Long,
    val expiresAt: Long,
    val totalBytes: Long,
    val entries: List<WorkspaceTrashEntry>,
)
