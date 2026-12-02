package top.wkbin.taixu.runtime.cleanup

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.core.database.repository.WorkspaceFileRegistryRepository
import top.wkbin.taixu.core.model.WorkspaceCleanupItem
import top.wkbin.taixu.core.model.WorkspaceCleanupLogEntry
import top.wkbin.taixu.core.model.WorkspaceCleanupPlan
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceTrashBatch

/** 工作区清理清单摘要，供新会话在清理前先读取登记表与历史清理日志。 */
data class WorkspaceCleanupInventory(
    val workspace: String,
    val registeredCount: Int,
    val registeredBytes: Long,
    val unregisteredCount: Int,
    val unregisteredBytes: Long,
    val managedTempCount: Int,
    val managedTempBytes: Long,
    val trashBatchCount: Int,
    val trashBytes: Long,
    val categoryBreakdown: Map<WorkspaceFileCategory, Pair<Int, Long>>,
    val recentLogs: List<WorkspaceCleanupLogEntry>,
)

/**
 * 工作区文件清理引擎：
 * - 基于文件登记表与托管临时区（.taixu-tmp/）生成分级清理计划；
 * - 未登记文件、源码/配置/密钥、活跃会话文件、Git 受保护文件一律落入 PROTECTED；
 * - 执行前复用运行时互斥锁并复核文件大小/mtime/fileKey；
 * - 默认移入同分区回收站（.taixu-trash/），大体积可重建缓存支持直接释放空间。
 */
class WorkspaceCleanupEngine(
    private val registry: WorkspaceFileRegistryRepository,
    private val workspaceRootFor: (String) -> File,
    private val trashManager: WorkspaceTrashManager = WorkspaceTrashManager(),
    private val withCleanupLock: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val gitProtectedPathsFor: suspend (File) -> Set<String> = { emptySet() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class SnapshotTarget(
        val item: WorkspaceCleanupItem,
        val path: Path,
        val modified: FileTime,
        val fileKey: Any?,
    )

    private data class CachedPlan(
        val plan: WorkspaceCleanupPlan,
        val workspaceRoot: File,
        val targets: Map<String, SnapshotTarget>,
    )

    private val mutex = Mutex()
    private val activePlans = LinkedHashMap<String, CachedPlan>()

    suspend fun inspectInventory(workspace: String): WorkspaceCleanupInventory = withContext(Dispatchers.IO) {
        val normalizedWorkspace = normalizeWorkspace(workspace)
        val root = workspaceRootFor(normalizedWorkspace)
        val records = registry.listByWorkspace(normalizedWorkspace)
            .associateBy { normalizeRelativePath(it.relativePath) }
        val logs = registry.listRecentCleanupLogs(normalizedWorkspace, limit = 10)
        val trashBatches = if (root.isDirectory) trashManager.listBatches(root) else emptyList()
        var registeredCount = 0
        var registeredBytes = 0L
        var unregisteredCount = 0
        var unregisteredBytes = 0L
        var tempCount = 0
        var tempBytes = 0L
        val breakdown = linkedMapOf<WorkspaceFileCategory, Pair<Int, Long>>()
        if (root.isDirectory) {
            for (scanned in WorkspaceCleanupClassifier.scanWorkspaceFiles(root)) {
                val record = records[scanned.relativePath]
                if (record != null) {
                    registeredCount++
                    registeredBytes += scanned.sizeBytes
                    val prev = breakdown[record.category] ?: (0 to 0L)
                    breakdown[record.category] = (prev.first + 1) to (prev.second + scanned.sizeBytes)
                } else if (isManagedTempPath(scanned.relativePath)) {
                    tempCount++
                    tempBytes += scanned.sizeBytes
                    val prev = breakdown[WorkspaceFileCategory.TEMP] ?: (0 to 0L)
                    breakdown[WorkspaceFileCategory.TEMP] = (prev.first + 1) to (prev.second + scanned.sizeBytes)
                } else {
                    unregisteredCount++
                    unregisteredBytes += scanned.sizeBytes
                }
            }
        }
        WorkspaceCleanupInventory(
            workspace = normalizedWorkspace,
            registeredCount = registeredCount,
            registeredBytes = registeredBytes,
            unregisteredCount = unregisteredCount,
            unregisteredBytes = unregisteredBytes,
            managedTempCount = tempCount,
            managedTempBytes = tempBytes,
            trashBatchCount = trashBatches.size,
            trashBytes = trashBatches.sumOf { it.totalBytes },
            categoryBreakdown = breakdown,
            recentLogs = logs,
        )
    }

    suspend fun generatePlan(
        workspace: String,
        activeSessionIds: Set<String> = emptySet(),
    ): WorkspaceCleanupPlan = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = clock()
            val normalizedWorkspace = normalizeWorkspace(workspace)
            val root = workspaceRootFor(normalizedWorkspace)
            val warnings = mutableListOf<String>()
            if (!root.isDirectory) {
                return@withLock WorkspaceCleanupPlan(
                    planId = "plan-$now-${UUID.randomUUID().toString().take(8)}",
                    workspace = normalizedWorkspace,
                    createdAt = now,
                    items = emptyList(),
                    warnings = listOf("工作区目录不存在：${root.absolutePath}"),
                )
            }
            val records = registry.listByWorkspace(normalizedWorkspace)
                .associateBy { normalizeRelativePath(it.relativePath) }
            val gitProtected = runCatching { gitProtectedPathsFor(root) }.getOrElse {
                warnings += "未能读取 Git 跟踪状态，已按保守规则保护源码与未登记文件。"
                emptySet()
            }
            val items = mutableListOf<WorkspaceCleanupItem>()
            val targets = linkedMapOf<String, SnapshotTarget>()
            var unregisteredCount = 0
            var unregisteredBytes = 0L
            for (scanned in WorkspaceCleanupClassifier.scanWorkspaceFiles(root)) {
                currentCoroutineContext().ensureActive()
                val record = records[scanned.relativePath]
                val item = WorkspaceCleanupClassifier.classifyFile(
                    scanned = scanned,
                    record = record,
                    activeSessionIds = activeSessionIds,
                    gitProtected = gitProtected,
                    now = now,
                )
                if (!item.registered && !isManagedTempPath(scanned.relativePath)) {
                    unregisteredCount++
                    unregisteredBytes += scanned.sizeBytes
                }
                items += item
                targets[item.relativePath] = SnapshotTarget(item, scanned.path, scanned.modified, scanned.fileKey)
            }
            val planId = "plan-$now-${UUID.randomUUID().toString().take(8)}"
            val plan = WorkspaceCleanupPlan(
                planId = planId,
                workspace = normalizedWorkspace,
                createdAt = now,
                items = items.sortedWith(
                    compareBy<WorkspaceCleanupItem> { it.tier.ordinal }.thenByDescending { it.sizeBytes },
                ),
                unregisteredCount = unregisteredCount,
                unregisteredBytes = unregisteredBytes,
                warnings = warnings,
            )
            activePlans[planId] = CachedPlan(plan, root, targets)
            while (activePlans.size > MAX_CACHED_PLANS) {
                activePlans.remove(activePlans.keys.first())
            }
            plan
        }
    }

    suspend fun applyPlan(
        planId: String,
        selectedPaths: Set<String>? = null,
        includeTiers: Set<WorkspaceCleanupTier> = setOf(WorkspaceCleanupTier.LOW_RISK),
        modeOverride: WorkspaceDeletionMode? = null,
        triggeredBySessionId: String? = null,
    ): AppResult<WorkspaceCleanupLogEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cached = activePlans[planId]
                ?: return@withLock AppResult.Failure(AppError(ErrorCode.CONFLICT, "清理计划不存在或已失效，请重新生成计划"))
            val requestedTargets = if (selectedPaths != null) {
                selectedPaths.map { normalizeRelativePath(it) }.mapNotNull { cached.targets[it] }
            } else {
                cached.targets.values.filter { it.item.tier in includeTiers }
            }
            val blocked = requestedTargets.filter { it.item.tier == WorkspaceCleanupTier.PROTECTED }
            if (blocked.isNotEmpty()) {
                val first = blocked.first().item
                return@withLock AppResult.Failure(
                    AppError(
                        ErrorCode.SECURITY,
                        "拒绝清理受保护文件（共 ${blocked.size} 个，如 ${first.relativePath}：${first.protectedReason}）",
                    ),
                )
            }
            val rootPath = cached.workspaceRoot.toPath().toAbsolutePath().normalize()
            val directTargets = mutableListOf<SnapshotTarget>()
            val trashRequests = mutableListOf<WorkspaceTrashManager.MoveRequest>()
            var skipped = 0
            var failed = 0
            var deletedCount = 0
            var releasedBytes = 0L
            var trashedCount = 0
            var trashedBytes = 0L
            var trashBatchId: String? = null
            val removedPaths = mutableListOf<String>()
            try {
                withCleanupLock {
                    for (target in requestedTargets) {
                        currentCoroutineContext().ensureActive()
                        if (!verifyUnchanged(rootPath, target)) {
                            skipped++
                            continue
                        }
                        val effectiveMode = modeOverride ?: target.item.recommendedMode
                        if (effectiveMode == WorkspaceDeletionMode.DIRECT) {
                            directTargets += target
                        } else {
                            trashRequests += WorkspaceTrashManager.MoveRequest(
                                relativePath = target.item.relativePath,
                                file = target.path,
                                sizeBytes = target.item.sizeBytes,
                                lastModifiedAt = target.modified.toMillis(),
                            )
                        }
                    }
                    for (target in directTargets) {
                        currentCoroutineContext().ensureActive()
                        try {
                            if (Files.deleteIfExists(target.path)) {
                                deletedCount++
                                releasedBytes += target.item.sizeBytes
                                removedPaths += target.item.relativePath
                            } else {
                                skipped++
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed++
                        }
                    }
                    if (trashRequests.isNotEmpty()) {
                        val moved = trashManager.moveToTrash(
                            workspace = cached.plan.workspace,
                            workspaceRoot = cached.workspaceRoot,
                            planId = planId,
                            requests = trashRequests,
                            now = clock(),
                        )
                        trashBatchId = moved.batch?.batchId
                        trashedCount = moved.movedPaths.size
                        trashedBytes = moved.batch?.totalBytes ?: 0L
                        failed += moved.failedPaths.size
                        removedPaths += moved.movedPaths
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return@withLock AppResult.Failure(AppError(ErrorCode.IO, error.message ?: "清理执行失败", error))
            }

            if (removedPaths.isNotEmpty()) {
                registry.deletePaths(cached.plan.workspace, removedPaths)
            }
            activePlans.remove(planId)
            val resolvedMode = when {
                modeOverride != null -> modeOverride
                trashedCount > 0 && deletedCount == 0 -> WorkspaceDeletionMode.TRASH
                else -> WorkspaceDeletionMode.DIRECT
            }
            val entry = WorkspaceCleanupLogEntry(
                id = "cleanup-${clock()}-${UUID.randomUUID().toString().take(8)}",
                planId = planId,
                workspace = cached.plan.workspace,
                triggeredBySessionId = triggeredBySessionId,
                executedAt = clock(),
                mode = resolvedMode,
                deletedCount = deletedCount,
                releasedBytes = releasedBytes,
                trashedCount = trashedCount,
                trashedBytes = trashedBytes,
                skippedCount = skipped,
                failedCount = failed,
                trashBatchId = trashBatchId,
                summary = buildString {
                    append("直接删除 $deletedCount 个（${releasedBytes}B）")
                    append("，移入回收站 $trashedCount 个（${trashedBytes}B）")
                    if (skipped > 0) append("，跳过 $skipped 个")
                    if (failed > 0) append("，失败 $failed 个")
                },
            )
            registry.recordCleanupLog(entry)
            AppResult.Success(entry)
        }
    }

    suspend fun listTrashBatches(workspace: String): List<WorkspaceTrashBatch> = withContext(Dispatchers.IO) {
        val root = workspaceRootFor(normalizeWorkspace(workspace))
        if (!root.isDirectory) emptyList() else trashManager.listBatches(root)
    }

    suspend fun restoreTrashBatch(workspace: String, batchId: String): AppResult<WorkspaceTrashManager.RestoreResult> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val root = workspaceRootFor(normalizeWorkspace(workspace))
                    var result: WorkspaceTrashManager.RestoreResult? = null
                    withCleanupLock { result = trashManager.restoreBatch(root, batchId) }
                    result!!
                }.fold(
                    onSuccess = { AppResult.Success(it) },
                    onFailure = {
                        if (it is CancellationException) throw it
                        AppResult.Failure(AppError(ErrorCode.IO, it.message ?: "恢复回收站批次失败", it))
                    },
                )
            }
        }

    suspend fun purgeTrash(workspace: String, batchId: String? = null): AppResult<WorkspaceTrashManager.PurgeResult> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val root = workspaceRootFor(normalizeWorkspace(workspace))
                    var result: WorkspaceTrashManager.PurgeResult? = null
                    withCleanupLock {
                        result = if (batchId.isNullOrBlank()) trashManager.purgeAll(root)
                        else trashManager.purgeBatch(root, batchId)
                    }
                    result!!
                }.fold(
                    onSuccess = { AppResult.Success(it) },
                    onFailure = {
                        if (it is CancellationException) throw it
                        AppResult.Failure(AppError(ErrorCode.IO, it.message ?: "清空回收站失败", it))
                    },
                )
            }
        }

    private fun verifyUnchanged(rootPath: Path, target: SnapshotTarget): Boolean {
        val normalized = target.path.toAbsolutePath().normalize()
        if (!normalized.startsWith(rootPath) || !Files.exists(normalized, NOFOLLOW_LINKS)) return false
        val attrs = runCatching {
            Files.readAttributes(normalized, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        }.getOrNull() ?: return false
        if (!attrs.isRegularFile || attrs.isSymbolicLink) return false
        return attrs.size() == target.item.sizeBytes &&
            attrs.lastModifiedTime() == target.modified &&
            attrs.fileKey() == target.fileKey
    }

    companion object {
        const val MANAGED_TEMP_DIR_NAME = WorkspaceCleanupClassifier.MANAGED_TEMP_DIR_NAME
        const val DIRECT_DELETE_THRESHOLD_BYTES = WorkspaceCleanupClassifier.DIRECT_DELETE_THRESHOLD_BYTES
        private const val MAX_CACHED_PLANS = 16

        fun normalizeWorkspace(workspace: String): String =
            WorkspaceCleanupClassifier.normalizeWorkspace(workspace)

        fun normalizeRelativePath(path: String): String =
            WorkspaceCleanupClassifier.normalizeRelativePath(path)

        fun isManagedTempPath(relativePath: String): Boolean =
            WorkspaceCleanupClassifier.isManagedTempPath(relativePath)
    }
}
