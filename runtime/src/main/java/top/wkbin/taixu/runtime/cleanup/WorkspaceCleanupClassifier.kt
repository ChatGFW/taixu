package top.wkbin.taixu.runtime.cleanup

import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import top.wkbin.taixu.core.model.WorkspaceCleanupItem
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.core.model.WorkspaceFileCategory
import top.wkbin.taixu.core.model.WorkspaceFileLifecycle
import top.wkbin.taixu.core.model.WorkspaceFileRecord

internal data class ScannedWorkspaceFile(
    val relativePath: String,
    val path: Path,
    val sizeBytes: Long,
    val modified: FileTime,
    val fileKey: Any?,
)

/** 工作区文件扫描、路径归一化与清理分级规则。 */
internal object WorkspaceCleanupClassifier {
    const val MANAGED_TEMP_DIR_NAME = ".taixu-tmp"
    const val DIRECT_DELETE_THRESHOLD_BYTES = 100L * 1024 * 1024
    private const val OLD_LOG_MS = 7L * 24 * 60 * 60 * 1000
    private const val STALE_REVIEW_MS = 30L * 24 * 60 * 60 * 1000
    private val SKIPPED_DIRS = setOf(".git", WorkspaceTrashManager.TRASH_DIR_NAME)
    private val PROTECTED_CATEGORIES = setOf(
        WorkspaceFileCategory.SOURCE,
        WorkspaceFileCategory.CONFIG,
        WorkspaceFileCategory.USER_FILE,
    )
    private val SENSITIVE_EXTENSIONS = setOf("pem", "key", "jks", "keystore", "p12", "pfx")

    fun normalizeWorkspace(workspace: String): String {
        val cleaned = workspace.trim().replace('\\', '/')
            .removePrefix("/workspace/").removePrefix("/workspace")
            .trim('/')
        return cleaned.ifBlank { "default" }
    }

    fun normalizeRelativePath(path: String): String =
        path.trim().replace('\\', '/').trimStart('/')

    fun isManagedTempPath(relativePath: String): Boolean {
        val normalized = normalizeRelativePath(relativePath)
        return normalized == MANAGED_TEMP_DIR_NAME || normalized.startsWith("$MANAGED_TEMP_DIR_NAME/")
    }

    fun isSensitiveOrProtectedPath(relativePath: String): Boolean {
        val name = relativePath.substringAfterLast('/').lowercase()
        if (name == ".env" || name.startsWith(".env.") || name.contains("secret") || name.contains("credential")) {
            return true
        }
        return name.substringAfterLast('.', "") in SENSITIVE_EXTENSIONS
    }

    fun scanWorkspaceFiles(root: File): List<ScannedWorkspaceFile> {
        val rootPath = root.toPath().toAbsolutePath().normalize()
        val result = mutableListOf<ScannedWorkspaceFile>()
        Files.walkFileTree(
            rootPath,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != rootPath) {
                        val name = dir.fileName?.toString().orEmpty()
                        if (attrs.isSymbolicLink || name in SKIPPED_DIRS) return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && !attrs.isSymbolicLink) {
                        val rel = rootPath.relativize(file).toString().replace('\\', '/')
                        result += ScannedWorkspaceFile(rel, file, attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return result
    }

    fun classifyFile(
        scanned: ScannedWorkspaceFile,
        record: WorkspaceFileRecord?,
        activeSessionIds: Set<String>,
        gitProtected: Set<String>,
        now: Long,
    ): WorkspaceCleanupItem {
        val path = scanned.relativePath
        val managedTemp = isManagedTempPath(path)
        if (isSensitiveOrProtectedPath(path)) {
            return WorkspaceCleanupItem(
                relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                tier = WorkspaceCleanupTier.PROTECTED, category = record?.category ?: WorkspaceFileCategory.CONFIG,
                registered = record != null, sessionId = record?.sessionId, originTool = record?.originTool,
                purpose = record?.purpose.orEmpty(), protectedReason = "敏感配置或密钥文件受保护",
            )
        }
        if (path in gitProtected) {
            return WorkspaceCleanupItem(
                relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                tier = WorkspaceCleanupTier.PROTECTED, category = record?.category ?: WorkspaceFileCategory.SOURCE,
                registered = record != null, sessionId = record?.sessionId, originTool = record?.originTool,
                purpose = record?.purpose.orEmpty(), protectedReason = "Git 已跟踪或存在未提交改动",
            )
        }
        if (record != null && record.sessionId.isNotBlank() && record.sessionId in activeSessionIds) {
            return WorkspaceCleanupItem(
                relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                tier = WorkspaceCleanupTier.PROTECTED, category = record.category,
                registered = true, sessionId = record.sessionId, originTool = record.originTool,
                purpose = record.purpose, rebuildable = record.rebuildable,
                protectedReason = "当前活跃会话正在使用",
            )
        }
        if (record == null) {
            if (managedTemp) {
                return WorkspaceCleanupItem(
                    relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                    tier = WorkspaceCleanupTier.LOW_RISK, category = WorkspaceFileCategory.TEMP,
                    registered = false, purpose = "托管临时目录（$MANAGED_TEMP_DIR_NAME）产物",
                    rebuildable = true,
                    recommendedMode = recommendedModeFor(scanned.sizeBytes, rebuildable = true),
                    recoveryHint = "临时目录文件，默认移入回收站保留 7 天",
                )
            }
            return WorkspaceCleanupItem(
                relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                tier = WorkspaceCleanupTier.PROTECTED, category = WorkspaceFileCategory.USER_FILE,
                registered = false, protectedReason = "未登记文件默认保留（禁止自动清理）",
            )
        }
        if (!record.deletable || record.category in PROTECTED_CATEGORIES || record.lifecycle == WorkspaceFileLifecycle.PERMANENT) {
            val ageMs = now - scanned.modified.toMillis()
            val tier = if (record.deletable && ageMs >= STALE_REVIEW_MS) WorkspaceCleanupTier.REVIEW_ONLY
            else WorkspaceCleanupTier.PROTECTED
            return WorkspaceCleanupItem(
                relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
                tier = tier, category = record.category, registered = true,
                sessionId = record.sessionId, originTool = record.originTool, purpose = record.purpose,
                rebuildable = record.rebuildable,
                protectedReason = if (tier == WorkspaceCleanupTier.PROTECTED) "源码/配置或持久文件受保护" else null,
                recommendedMode = WorkspaceDeletionMode.TRASH,
                recoveryHint = if (tier == WorkspaceCleanupTier.REVIEW_ONLY) "长期未改动，需人工逐项确认；默认进回收站" else "",
            )
        }
        val tier = when {
            managedTemp || record.lifecycle == WorkspaceFileLifecycle.TEMP || record.category == WorkspaceFileCategory.TEMP ->
                WorkspaceCleanupTier.LOW_RISK
            record.category == WorkspaceFileCategory.LOG && (now - scanned.modified.toMillis() >= OLD_LOG_MS) ->
                WorkspaceCleanupTier.LOW_RISK
            record.category in setOf(WorkspaceFileCategory.CACHE, WorkspaceFileCategory.BUILD_ARTIFACT, WorkspaceFileCategory.DOWNLOAD) ->
                WorkspaceCleanupTier.RECOMMENDED
            else -> WorkspaceCleanupTier.REVIEW_ONLY
        }
        val mode = recommendedModeFor(scanned.sizeBytes, record.rebuildable)
        val hint = when {
            mode == WorkspaceDeletionMode.DIRECT -> "大体积可重建产物，建议直接释放空间（删后需重新构建或下载）"
            record.rebuildable -> "可重建，默认移入回收站保留 7 天"
            else -> "默认移入回收站保留 7 天，可按批次撤销"
        }
        return WorkspaceCleanupItem(
            relativePath = path, sizeBytes = scanned.sizeBytes, lastModifiedAt = scanned.modified.toMillis(),
            tier = tier, category = record.category, registered = true,
            sessionId = record.sessionId, originTool = record.originTool, purpose = record.purpose,
            rebuildable = record.rebuildable, recommendedMode = mode, recoveryHint = hint,
        )
    }

    fun recommendedModeFor(sizeBytes: Long, rebuildable: Boolean): WorkspaceDeletionMode =
        if (rebuildable && sizeBytes >= DIRECT_DELETE_THRESHOLD_BYTES) WorkspaceDeletionMode.DIRECT
        else WorkspaceDeletionMode.TRASH
}
