package top.wkbin.taixu.runtime.cleanup

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.model.WorkspaceTrashBatch
import top.wkbin.taixu.core.model.WorkspaceTrashEntry

/**
 * 同分区工作区回收站：把待删文件原子移动到 `<workspace>/.taixu-trash/<batchId>/`，
 * 保留 manifest.json 以便按批次一键撤销或到期自动清空。
 */
class WorkspaceTrashManager(
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
) {
    data class MoveRequest(
        val relativePath: String,
        val file: Path,
        val sizeBytes: Long,
        val lastModifiedAt: Long,
    )

    data class MoveResult(
        val batch: WorkspaceTrashBatch?,
        val movedPaths: List<String>,
        val failedPaths: List<String>,
    )

    data class RestoreResult(
        val batchId: String,
        val restoredCount: Int,
        val skippedCount: Int,
        val failedCount: Int,
        val restoredBytes: Long,
    )

    data class PurgeResult(
        val purgedBatches: Int,
        val releasedBytes: Long,
    )

    fun moveToTrash(
        workspace: String,
        workspaceRoot: File,
        planId: String,
        requests: List<MoveRequest>,
        now: Long = System.currentTimeMillis(),
    ): MoveResult {
        if (requests.isEmpty()) return MoveResult(null, emptyList(), emptyList())
        val batchId = "trash-${now}-${UUID.randomUUID().toString().take(8)}"
        val batchDir = File(trashRoot(workspaceRoot), batchId)
        val payloadDir = File(batchDir, "files")
        if (!payloadDir.mkdirs() && !payloadDir.isDirectory) {
            return MoveResult(null, emptyList(), requests.map { it.relativePath })
        }
        val entries = mutableListOf<WorkspaceTrashEntry>()
        val moved = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val rootPath = workspaceRoot.toPath().toAbsolutePath().normalize()
        for ((index, req) in requests.withIndex()) {
            val normalizedFile = req.file.toAbsolutePath().normalize()
            if (!normalizedFile.startsWith(rootPath) || Files.isSymbolicLink(normalizedFile)) {
                failed += req.relativePath
                continue
            }
            val trashFileName = "${index.toString().padStart(4, '0')}_${normalizedFile.fileName}"
            val target = payloadDir.toPath().resolve(trashFileName)
            val ok = runCatching {
                try {
                    Files.move(normalizedFile, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    Files.move(normalizedFile, target)
                }
                true
            }.getOrDefault(false)
            if (ok) {
                moved += req.relativePath
                entries += WorkspaceTrashEntry(
                    relativePath = req.relativePath,
                    trashFileName = trashFileName,
                    sizeBytes = req.sizeBytes,
                    originalModifiedAt = req.lastModifiedAt,
                )
            } else {
                failed += req.relativePath
            }
        }
        if (entries.isEmpty()) {
            batchDir.deleteRecursively()
            return MoveResult(null, emptyList(), failed)
        }
        val batch = WorkspaceTrashBatch(
            batchId = batchId,
            planId = planId,
            workspace = workspace,
            createdAt = now,
            expiresAt = now + retentionMs,
            totalBytes = entries.sumOf { it.sizeBytes },
            entries = entries,
        )
        File(batchDir, MANIFEST_FILE).writeText(json.encodeToString(batch), Charsets.UTF_8)
        return MoveResult(batch, moved, failed)
    }

    fun listBatches(workspaceRoot: File): List<WorkspaceTrashBatch> {
        val root = trashRoot(workspaceRoot)
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
            ?.mapNotNull { dir -> readManifest(dir) }
            ?.sortedByDescending { it.createdAt }
            .orEmpty()
    }

    fun restoreBatch(workspaceRoot: File, batchId: String): RestoreResult {
        val batchDir = resolveBatchDir(workspaceRoot, batchId)
            ?: throw IllegalArgumentException("找不到回收站批次：$batchId")
        val manifest = readManifest(batchDir)
            ?: throw IllegalArgumentException("回收站批次清单已损坏：$batchId")
        val rootPath = workspaceRoot.toPath().toAbsolutePath().normalize()
        val payloadDir = File(batchDir, "files").toPath()
        var restored = 0
        var skipped = 0
        var failed = 0
        var restoredBytes = 0L
        val remaining = mutableListOf<WorkspaceTrashEntry>()
        for (entry in manifest.entries) {
            val source = payloadDir.resolve(entry.trashFileName).normalize()
            val target = rootPath.resolve(entry.relativePath).normalize()
            if (!source.startsWith(payloadDir) || !target.startsWith(rootPath) || !Files.exists(source, NOFOLLOW_LINKS)) {
                failed++
                continue
            }
            if (Files.exists(target, NOFOLLOW_LINKS)) {
                // 不静默覆盖已新建的同名文件，保留在回收站中供用户处理
                skipped++
                remaining += entry
                continue
            }
            val ok = runCatching {
                target.parent?.let { Files.createDirectories(it) }
                try {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    Files.move(source, target)
                }
                true
            }.getOrDefault(false)
            if (ok) {
                restored++
                restoredBytes += entry.sizeBytes
            } else {
                failed++
                remaining += entry
            }
        }
        if (remaining.isEmpty()) {
            batchDir.deleteRecursively()
        } else {
            val updated = manifest.copy(
                entries = remaining,
                totalBytes = remaining.sumOf { it.sizeBytes },
            )
            File(batchDir, MANIFEST_FILE).writeText(json.encodeToString(updated), Charsets.UTF_8)
        }
        return RestoreResult(batchId, restored, skipped, failed, restoredBytes)
    }

    fun purgeBatch(workspaceRoot: File, batchId: String): PurgeResult {
        val batchDir = resolveBatchDir(workspaceRoot, batchId) ?: return PurgeResult(0, 0L)
        val bytes = readManifest(batchDir)?.totalBytes ?: directorySize(batchDir)
        val deleted = batchDir.deleteRecursively()
        return if (deleted) PurgeResult(1, bytes) else PurgeResult(0, 0L)
    }

    fun purgeAll(workspaceRoot: File): PurgeResult {
        val batches = listBatches(workspaceRoot)
        var count = 0
        var bytes = 0L
        for (batch in batches) {
            val r = purgeBatch(workspaceRoot, batch.batchId)
            count += r.purgedBatches
            bytes += r.releasedBytes
        }
        return PurgeResult(count, bytes)
    }

    fun purgeExpired(workspaceRoot: File, now: Long = System.currentTimeMillis()): PurgeResult {
        var count = 0
        var bytes = 0L
        for (batch in listBatches(workspaceRoot)) {
            if (batch.expiresAt <= now) {
                val r = purgeBatch(workspaceRoot, batch.batchId)
                count += r.purgedBatches
                bytes += r.releasedBytes
            }
        }
        return PurgeResult(count, bytes)
    }

    private fun trashRoot(workspaceRoot: File): File = File(workspaceRoot, TRASH_DIR_NAME)

    private fun resolveBatchDir(workspaceRoot: File, batchId: String): File? {
        if (batchId.isBlank() || batchId.contains('/') || batchId.contains('\\') || batchId == "." || batchId == "..") {
            return null
        }
        val dir = File(trashRoot(workspaceRoot), batchId)
        return dir.takeIf { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
    }

    private fun readManifest(batchDir: File): WorkspaceTrashBatch? {
        val file = File(batchDir, MANIFEST_FILE)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<WorkspaceTrashBatch>(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun directorySize(dir: File): Long =
        dir.walkTopDown().filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.sumOf { it.length() }

    companion object {
        const val TRASH_DIR_NAME = ".taixu-trash"
        private const val MANIFEST_FILE = "manifest.json"
        const val DEFAULT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    }
}
