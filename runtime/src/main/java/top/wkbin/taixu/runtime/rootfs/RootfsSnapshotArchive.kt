package top.wkbin.taixu.runtime.rootfs

import com.github.luben.zstd.ZstdOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import top.wkbin.taixu.core.common.files.SafeFileTree
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.recovery.RuntimeRecoveryCoordinator

/**
 * RootFS 容器快照备份、检验、跨设备迁移与克隆引擎。
 *
 * - 导出前协同 [RuntimeRecoveryCoordinator] 清理孤儿 PRoot 进程，流式写入
 *   `.taixu-snapshot/manifest.json` + RootFS + 可选用户主目录，并输出旁路 `.sha256`；
 * - 导入时校验 SHA-256、通过 `staging + RootfsValidator + RootfsUpgradeTransaction` 原子切换，
 *   确保半途失败绝不破坏线上容器；
 * - 支持一键将已配好环境的目标发行版克隆为新的沙箱实例（[cloneDistro]）。
 */
class RootfsSnapshotArchive(
    private val pathManager: RuntimePathManager,
    private val tarStreamExtractor: TarStreamExtractor,
    private val rootfsValidator: RootfsValidator,
    private val recoveryCoordinator: RuntimeRecoveryCoordinator? = null,
    private val logger: AppLogger,
) {
    private val upgradeTx = RootfsUpgradeTransaction(pathManager, logger)

    fun snapshotsDir(): File = File(pathManager.baseDir, "snapshots")

    fun listSnapshots(): List<SnapshotFileInfo> {
        val dir = snapshotsDir()
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".tar.zst") || f.name.endsWith(".tar.gz") || f.name.endsWith(".tar.xz"))
        }?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val sidecar = File(file.parentFile, "${file.name}.sha256")
                val expectedSha = if (sidecar.isFile) {
                    runCatching { sidecar.readText(Charsets.UTF_8).trim().split(Regex("\\s+")).firstOrNull() }.getOrNull()
                } else {
                    null
                }
                SnapshotFileInfo(
                    file = file,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    expectedSha256 = expectedSha,
                    manifest = inspectSnapshot(file),
                )
            }
            .orEmpty()
    }

    fun deleteSnapshot(file: File): Boolean {
        val sidecar = File(file.parentFile, "${file.name}.sha256")
        sidecar.delete()
        return file.delete()
    }

    suspend fun exportSnapshot(
        distroId: String,
        outputFile: File? = null,
        compression: SnapshotCompression = SnapshotCompression.AUTO,
        includeHome: Boolean = true,
    ): AppResult<SnapshotExportResult> = withContext(Dispatchers.IO) {
        val safeId = distroId.lowercase().trim()
        val rootfs = pathManager.rootfsDir(safeId)
        if (!pathManager.isDistroInstalled(safeId) || !rootfs.isDirectory) {
            return@withContext AppResult.Failure(AppError(ErrorCode.RUNTIME_NOT_INITIALIZED, "发行版 $safeId 尚未安装"))
        }
        val reap = recoveryCoordinator?.reapOrphanedProot(safeId, allowObservationGap = true)
        if (reap?.ownedRemaining == true) {
            return@withContext AppResult.Failure(
                AppError(ErrorCode.CONFLICT, "发行版 $safeId 仍有活动 PRoot 进程运行，请先停止后再导出快照"),
            )
        }

        val resolvedCompression = resolveCompression(compression)
        val nowMs = System.currentTimeMillis()
        val target = outputFile ?: run {
            val dir = snapshotsDir().apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
            File(dir, "$safeId-$stamp.${resolvedCompression.extension}")
        }
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val initialManifest = RootfsSnapshotManifest(
            distroId = safeId,
            rootfsVersion = pathManager.rootfsVersion(safeId),
            rootfsDigest = pathManager.rootfsDigest(safeId),
            createdAtMs = nowMs,
            compression = resolvedCompression.wireName,
            entryCount = 0,
            includesHome = includeHome && pathManager.homeDir(safeId).isDirectory,
        )

        return@withContext runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            var finalEntries = 0
            DigestOutputStream(BufferedOutputStream(FileOutputStream(tmp), STREAM_BUFFER_BYTES), md).use { digestOut ->
                openCompressedStream(digestOut, resolvedCompression).use { compressedOut ->
                    TarStreamWriter(compressedOut).use { tar ->
                        val manifestBytes = RootfsSnapshotManifestReader.encode(initialManifest)
                        tar.writeBytesEntry(MANIFEST_TAR_PATH, manifestBytes)
                        tar.writeDirectoryTree(rootfs, archivePrefix = "")
                        if (initialManifest.includesHome) {
                            tar.writeDirectoryTree(
                                rootDir = pathManager.homeDir(safeId),
                                archivePrefix = HOME_TAR_PREFIX,
                                excludeTopDirs = emptySet(),
                            )
                        }
                        finalEntries = tar.writtenEntries
                    }
                }
            }
            atomicReplaceFile(tmp, target)
            val shaHex = md.digest().joinToString("") { "%02x".format(it) }
            val finalManifest = initialManifest.copy(entryCount = finalEntries)
            upgradeTx.writeAtomicSynced(
                File(target.parentFile, "${target.name}.sha256"),
                "$shaHex  ${target.name}\n",
            )
            logger.i("Exported snapshot for $safeId -> ${target.name} (${target.length()} bytes)")
            AppResult.Success(
                SnapshotExportResult(
                    archiveFile = target,
                    manifest = finalManifest,
                    archiveSha256 = shaHex,
                    archiveBytes = target.length(),
                ),
            )
        }.getOrElse { err ->
            tmp.delete()
            logger.e("Failed to export snapshot for $safeId", err)
            AppResult.Failure(AppError(ErrorCode.IO, "导出容器快照失败：${err.message}", err))
        }
    }

    fun inspectSnapshot(archiveFile: File): RootfsSnapshotManifest? {
        if (!archiveFile.isFile) return null
        return runCatching {
            RootfsArchiveStreams.openArchiveStream(archiveFile).use { input ->
                RootfsSnapshotManifestReader.readFirstManifestEntry(input, MANIFEST_TAR_PATH)
            }
        }.getOrNull()
    }

    suspend fun importSnapshot(
        archiveFile: File,
        targetDistroId: String,
        expectedSha256: String? = null,
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val safeId = targetDistroId.lowercase().trim()
        if (!safeId.matches(DISTRO_ID_REGEX)) {
            return@withContext AppResult.Failure(AppError(ErrorCode.IO, "目标发行版 ID 不合法：$safeId"))
        }
        if (!archiveFile.isFile) {
            return@withContext AppResult.Failure(AppError(ErrorCode.IO, "快照文件不存在：${archiveFile.name}"))
        }
        val sidecarSha = expectedSha256 ?: run {
            val f = File(archiveFile.parentFile, "${archiveFile.name}.sha256")
            if (f.isFile) f.readText(Charsets.UTF_8).trim().split(Regex("\\s+")).firstOrNull() else null
        }
        if (!sidecarSha.isNullOrBlank()) {
            val verified = RootfsArchiveStreams.verifyStreamSha256(
                openStream = { archiveFile.inputStream().buffered() },
                expectedBytes = archiveFile.length(),
                expectedSha256 = sidecarSha,
            )
            if (!verified) {
                return@withContext AppResult.Failure(AppError(ErrorCode.CHECKSUM, "快照文件 SHA-256 校验未通过，文件可能已损坏或被篡改"))
            }
        }
        val reap = recoveryCoordinator?.reapOrphanedProot(safeId, allowObservationGap = true)
        if (reap?.ownedRemaining == true) {
            return@withContext AppResult.Failure(AppError(ErrorCode.CONFLICT, "目标沙箱 $safeId 正在运行，请先停止后再导入快照"))
        }

        val manifest = inspectSnapshot(archiveFile)
        val staging = pathManager.stagingRootfsDir(safeId)
        SafeFileTree.delete(staging)
        staging.mkdirs()
        upgradeTx.recoverIfInterrupted(safeId)
        upgradeTx.beginPreparing(safeId)

        return@withContext runCatching {
            RootfsArchiveStreams.openArchiveStream(archiveFile).use { input ->
                tarStreamExtractor.extract(input, staging, handleWhiteouts = false)
            }
            val metaRoot = File(staging, SNAPSHOT_META_DIR)
            val stagedHome = File(metaRoot, "home").takeIf { it.isDirectory }
            val homeDir = pathManager.homeDir(safeId)
            if (stagedHome != null) {
                val nextHome = File(homeDir.parentFile, "${homeDir.name}.next")
                SafeFileTree.delete(nextHome)
                check(stagedHome.renameTo(nextHome)) { "无法暂存快照用户主目录" }
                SafeFileTree.delete(metaRoot)
                rootfsValidator.validate(staging)
                val target = pathManager.rootfsDir(safeId)
                val backup = upgradeTx.swapRootfs(
                    distroId = safeId,
                    staging = staging,
                    retainBackup = true,
                    version = manifest?.rootfsVersion ?: "snapshot-${manifest?.createdAtMs ?: 0L}",
                    digest = sidecarSha ?: manifest?.rootfsDigest ?: "snapshot",
                )
                SafeFileTree.delete(homeDir)
                check(nextHome.renameTo(homeDir)) { "无法恢复用户主目录" }
                upgradeTx.commit(
                    safeId,
                    manifest?.rootfsVersion ?: "snapshot",
                    sidecarSha ?: manifest?.rootfsDigest ?: "snapshot",
                )
                backup?.let { SafeFileTree.delete(it) }
                pathManager.ensureDistroDirectories(safeId)
                AppResult.Success(target)
            } else {
                SafeFileTree.delete(metaRoot)
                rootfsValidator.validate(staging)
                val target = pathManager.rootfsDir(safeId)
                upgradeTx.swapRootfs(
                    distroId = safeId,
                    staging = staging,
                    retainBackup = false,
                    version = manifest?.rootfsVersion ?: "snapshot",
                    digest = sidecarSha ?: manifest?.rootfsDigest ?: "snapshot",
                )
                upgradeTx.commit(
                    safeId,
                    manifest?.rootfsVersion ?: "snapshot",
                    sidecarSha ?: manifest?.rootfsDigest ?: "snapshot",
                )
                pathManager.ensureDistroDirectories(safeId)
                AppResult.Success(target)
            }
        }.getOrElse { err ->
            SafeFileTree.delete(staging)
            logger.e("Failed to import snapshot into $safeId", err)
            AppResult.Failure(AppError(ErrorCode.IO, "导入容器快照失败：${err.message}", err))
        }
    }

    suspend fun cloneDistro(
        sourceDistroId: String,
        targetDistroId: String,
        includeHome: Boolean = true,
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val safeSrc = sourceDistroId.lowercase().trim()
        val safeDst = targetDistroId.lowercase().trim()
        if (safeSrc == safeDst) {
            return@withContext AppResult.Failure(AppError(ErrorCode.CONFLICT, "源发行版与目标实例名称不能相同"))
        }
        val tmpArchive = File(pathManager.cacheDir, "clone-$safeSrc-$safeDst-${System.currentTimeMillis()}.tar.gz")
        try {
            when (val exported = exportSnapshot(safeSrc, tmpArchive, SnapshotCompression.GZIP, includeHome)) {
                is AppResult.Failure -> return@withContext exported
                is AppResult.Success -> Unit
            }
            importSnapshot(tmpArchive, safeDst)
        } finally {
            deleteSnapshot(tmpArchive)
        }
    }

    private fun resolveCompression(requested: SnapshotCompression): SnapshotCompression {
        if (requested != SnapshotCompression.AUTO && requested != SnapshotCompression.ZSTD) return requested
        val probe = runCatching {
            val testOut = java.io.ByteArrayOutputStream()
            ZstdOutputStream(testOut).use { it.write(byteArrayOf(1)) }
            SnapshotCompression.ZSTD
        }.getOrNull()
        return probe ?: SnapshotCompression.GZIP
    }

    private fun openCompressedStream(raw: OutputStream, compression: SnapshotCompression): OutputStream = when (compression) {
        SnapshotCompression.ZSTD -> ZstdOutputStream(raw)
        SnapshotCompression.XZ -> XZOutputStream(raw, LZMA2Options(LZMA2Options.PRESET_DEFAULT))
        SnapshotCompression.GZIP, SnapshotCompression.AUTO -> GZIPOutputStream(raw, STREAM_BUFFER_BYTES)
    }

    private companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
        const val SNAPSHOT_META_DIR = "__taixu_snapshot__"
        const val MANIFEST_TAR_PATH = "__taixu_snapshot__/manifest.json"
        const val HOME_TAR_PREFIX = "__taixu_snapshot__/home"
        val DISTRO_ID_REGEX = Regex("[a-z0-9][a-z0-9_-]{0,31}")
    }
}
