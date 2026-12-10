package top.wkbin.taixu.runtime.rootfs

import com.github.luben.zstd.ZstdInputStream
import top.wkbin.taixu.core.common.files.SafeFileTree
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.runtime.DistributionSpec
import top.wkbin.taixu.runtime.DownloadProgress
import top.wkbin.taixu.runtime.RegistryRoute
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.RootfsUpdateInfo
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class RootfsInstaller(
    private val pathManager: RuntimePathManager,
    private val tarStreamExtractor: TarStreamExtractor,
    private val rootfsValidator: RootfsValidator,
    private val logger: AppLogger,
    private val ociRegistryClient: OciRegistryClient,
    private val lxcImagesClient: LxcImagesClient,
) {
    private var pendingUpdateBackup: File? = null
    private var pendingUpdateVersion: String? = null
    private var pendingUpdateDigest: String? = null
    private val upgradeTx = RootfsUpgradeTransaction(pathManager, logger)

    suspend fun checkForUpdate(
        distribution: DistributionSpec,
        route: RegistryRoute,
    ): RootfsUpdateInfo = withContext(Dispatchers.IO) {
        val latest = ociRegistryClient.resolve(distribution, route)
        val currentDigest = pathManager.rootfsDigest(distribution.id)
        RootfsUpdateInfo(
            distroId = distribution.id,
            imageReference = distribution.imageReference,
            currentVersion = pathManager.rootfsVersion(distribution.id),
            currentDigest = currentDigest,
            latestDigest = latest.digest,
            hasUpdate = currentDigest.isNullOrBlank() || !currentDigest.equals(latest.digest, ignoreCase = true),
        )
    }

    suspend fun installOci(
        distribution: DistributionSpec,
        route: RegistryRoute,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val distroId = distribution.id.lowercase()
        val distroTargetDir = pathManager.rootfsDir(distroId)
        val staging = prepareStaging(distroId)
        upgradeTx.recoverIfInterrupted(distroId)
        upgradeTx.beginPreparing(distroId)
        try {
            val image = pullInto(distribution, route, staging, onProgress)
            rootfsValidator.validate(staging)
            if (pathManager.isDistroInstalled(distroId)) preserveUserDirectories(distroTargetDir, staging)
            replaceRootfs(distroId, staging, retainBackup = false)
            markInstalled(distroId, image)
            pathManager.homeDir(distroId).mkdirs()
            logger.i("Installed ${distribution.imageReference} through OCI into $distroTargetDir")
            AppResult.Success(distroTargetDir)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            SafeFileTree.delete(pathManager.stagingRootfsDir(distroId))
            logger.e("Failed to install OCI rootfs for $distroId", throwable)
            failure("OCI RootFS ($distroId) 安装失败", throwable)
        }
    }

    suspend fun importArchive(
        distroId: String,
        archive: File,
        version: String = "local-import",
        digest: String = "local-${archive.length()}-${archive.lastModified()}",
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val safeId = distroId.lowercase().trim()
        require(safeId.matches(Regex("[a-z0-9][a-z0-9_-]{0,31}"))) { "Linux 发行版 ID 无效" }
        require(archive.isFile) { "导入文件不存在" }
        extractAndCommitArchive(safeId, version, digest) { RootfsArchiveStreams.openArchiveStream(archive) }
    }

    /** 直接从内存或 APK 资产流导入 RootFS，避免产生百兆级临时归档副本。 */
    suspend fun importDirectArchive(
        distroId: String,
        bundled: DirectBundledRootfs,
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val safeId = distroId.lowercase().trim()
        require(safeId.matches(Regex("[a-z0-9][a-z0-9_-]{0,31}"))) { "Linux 发行版 ID 无效" }
        extractAndCommitArchive(safeId, bundled.version, "bundled:${bundled.assetId}") {
            RootfsArchiveStreams.openDirectArchiveStream(bundled.archiveName, bundled.openSequential, bundled.openSeekable)
        }
    }

    private suspend fun extractAndCommitArchive(
        safeId: String,
        version: String,
        digest: String,
        openTarStream: () -> InputStream,
    ): AppResult<File> {
        val staging = prepareStaging(safeId)
        upgradeTx.recoverIfInterrupted(safeId)
        upgradeTx.beginPreparing(safeId)
        return try {
            openTarStream().use { tarStreamExtractor.extract(it, staging, handleWhiteouts = false) }
            val actualRoot = staging.normalizedImportRoot()
            if (actualRoot != staging) {
                val normalized = File(staging.parentFile, "rootfs.normalized")
                SafeFileTree.delete(normalized)
                check(actualRoot.renameTo(normalized)) { "无法整理导入 RootFS" }
                SafeFileTree.delete(staging)
                check(normalized.renameTo(staging)) { "无法提交导入 RootFS" }
            }
            rootfsValidator.validate(staging)
            val target = pathManager.rootfsDir(safeId)
            if (pathManager.isDistroInstalled(safeId)) preserveUserDirectories(target, staging)
            replaceRootfs(safeId, staging, retainBackup = false)
            markInstalled(safeId, OciRegistryClient.ImageInfo(version, digest))
            pathManager.homeDir(safeId).mkdirs()
            AppResult.Success(target)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            SafeFileTree.delete(staging)
            logger.e("Failed to import rootfs archive for $safeId", throwable)
            failure("导入 RootFS（$safeId）失败", throwable)
        }
    }

    suspend fun updateOci(
        distribution: DistributionSpec,
        route: RegistryRoute,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val distroId = distribution.id.lowercase()
        val distroTargetDir = pathManager.rootfsDir(distroId)
        if (!pathManager.isDistroInstalled(distroId)) return@withContext installOci(distribution, route, onProgress)
        upgradeTx.recoverIfInterrupted(distroId)
        upgradeTx.beginPreparing(distroId)
        try {
            val staging = prepareStaging(distroId)
            val image = pullInto(distribution, route, staging, onProgress)
            rootfsValidator.validate(staging)
            preserveUserDirectories(distroTargetDir, staging)
            pendingUpdateVersion = image.version
            pendingUpdateDigest = image.digest
            pendingUpdateBackup = upgradeTx.swapRootfs(
                distroId = distroId,
                staging = staging,
                retainBackup = true,
                version = image.version,
                digest = image.digest,
            )
            AppResult.Success(distroTargetDir)
        } catch (cancellation: CancellationException) {
            rollbackPendingUpdate(distroId)
            throw cancellation
        } catch (throwable: Throwable) {
            SafeFileTree.delete(pathManager.stagingRootfsDir(distroId))
            if (pendingUpdateBackup != null || pathManager.rootfsPreviousDir(distroId).exists()) {
                rollbackPendingUpdate(distroId)
            }
            logger.e("Failed to update OCI rootfs for $distroId", throwable)
            failure("OCI RootFS ($distroId) 更新失败", throwable)
        }
    }

    suspend fun uninstallDistro(distroId: String): AppResult<Unit> = withContext(Dispatchers.IO) {
        val safeId = distroId.lowercase().trim()
        val dir = pathManager.distroDir(safeId)
        if (!dir.exists()) {
            return@withContext AppResult.Success(Unit)
        }
        try {
            SafeFileTree.delete(dir)
            logger.i("Uninstalled distro $safeId from disk")
            AppResult.Success(Unit)
        } catch (e: Exception) {
            logger.e("Failed to uninstall distro $safeId", e)
            AppResult.Failure(AppError(ErrorCode.IO, "卸载系统失败：${e.message}", e))
        }
    }

    suspend fun rollbackPendingUpdate(distroId: String = "ubuntu"): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val rolledBack = upgradeTx.rollback(distroId)
        if (rolledBack) {
            pendingUpdateBackup = null
            pendingUpdateVersion = null
            pendingUpdateDigest = null
        }
        rolledBack
    }

    suspend fun finalizePendingUpdate(distroId: String = "ubuntu") = withContext(NonCancellable + Dispatchers.IO) {
        val version = pendingUpdateVersion ?: pathManager.rootfsVersion(distroId).orEmpty()
        val digest = pendingUpdateDigest ?: pathManager.rootfsDigest(distroId).orEmpty()
        upgradeTx.commit(distroId, version, digest)
        pendingUpdateBackup = null
        pendingUpdateVersion = null
        pendingUpdateDigest = null
    }

    private fun prepareStaging(distroId: String): File {
        pathManager.ensureDirectories()
        val staging = pathManager.stagingRootfsDir(distroId)
        SafeFileTree.delete(staging)
        staging.mkdirs()
        return staging
    }

    suspend fun resetDistro(
        distribution: DistributionSpec,
        route: RegistryRoute = RegistryRoute.AUTO,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): AppResult<File> = withContext(Dispatchers.IO) {
        val distroId = distribution.id.lowercase().trim()
        runCatching { OciImageReference.parse(distribution.imageReference) }
            .onFailure { return@withContext failure("重置沙箱 ($distroId) 失败", it) }
        val distroTargetDir = pathManager.rootfsDir(distroId)
        val staging = prepareStaging(distroId)
        upgradeTx.recoverIfInterrupted(distroId)
        upgradeTx.beginPreparing(distroId)
        try {
            val image = restoreFromCacheOrPull(distribution, route, staging, onProgress)
            rootfsValidator.validate(staging)
            replaceRootfs(distroId, staging, retainBackup = false)
            markInstalled(distroId, image)
            SafeFileTree.delete(pathManager.homeDir(distroId))
            pathManager.homeDir(distroId).mkdirs()
            pathManager.ensureDistroDirectories(distroId)
            pathManager.cleanupStalePtyMarkers(distroId)
            pathManager.invalidateDistroSizeCache(distroId)
            logger.i("Reset distro ${distribution.displayName} ($distroId) to pristine state at $distroTargetDir")
            AppResult.Success(distroTargetDir)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            SafeFileTree.delete(pathManager.stagingRootfsDir(distroId))
            logger.e("Failed to reset rootfs for $distroId", throwable)
            failure("重置沙箱 ($distroId) 失败", throwable)
        }
    }

    private suspend fun restoreFromCacheOrPull(
        distribution: DistributionSpec,
        route: RegistryRoute,
        staging: File,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): OciRegistryClient.ImageInfo {
        val distroId = distribution.id.lowercase().trim()
        val layersMarker = pathManager.distroLayersFile(distroId)
        val applyLayer: suspend (File, String) -> Unit = { layer, mediaType ->
            openLayerStream(layer, mediaType).use {
                tarStreamExtractor.extract(it, staging, handleWhiteouts = true)
            }
        }
        if (layersMarker.isFile && "@" !in distribution.imageReference) {
            val lines = layersMarker.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            val cachedLayers = lines.mapNotNull { line ->
                val parts = line.split(":", limit = 3)
                if (parts.size >= 3) {
                    val type = parts[0]
                    val fileName = parts[1]
                    val mediaType = parts[2]
                    if ('/' in fileName || '\\' in fileName || ".." in fileName) return@mapNotNull null
                    val folder = if (type == "lxc") File(pathManager.cacheDir, "lxc_images") else File(pathManager.cacheDir, "oci_layers")
                    val file = File(folder, fileName)
                    val verified = if (type == "lxc") file.isFile && file.length() > 0 else OciLayerStore.verifyCachedLayerFile(file)
                    if (verified) Pair(file, mediaType) else null
                } else null
            }
            if (cachedLayers.size == lines.size && cachedLayers.isNotEmpty()) {
                logger.i("Found ${cachedLayers.size} cached layers for $distroId, restoring offline in 0-traffic mode")
                val totalBytes = cachedLayers.sumOf { it.first.length() }
                var unpackedBytes = 0L
                cachedLayers.forEachIndexed { index, (file, mediaType) ->
                    applyLayer(file, mediaType)
                    unpackedBytes += file.length()
                    onProgress(DownloadProgress(unpackedBytes, totalBytes))
                    logger.i("Extracted cached layer ${index + 1}/${cachedLayers.size}: ${file.name}")
                }
                val version = pathManager.rootfsVersion(distroId) ?: "oci-cached-${distribution.id}"
                val digest = pathManager.rootfsDigest(distroId) ?: "cached"
                return OciRegistryClient.ImageInfo(version, digest)
            }
        }
        return pullInto(distribution, route, staging, onProgress)
    }
    private suspend fun pullInto(
        distribution: DistributionSpec,
        route: RegistryRoute,
        staging: File,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): OciRegistryClient.ImageInfo {
        val distroId = distribution.id.lowercase().trim()
        OciImageReference.parse(distribution.imageReference)
        val recordedLayers = mutableListOf<String>()
        val applyLayer: suspend (File, String) -> Unit = { layer, mediaType ->
            val type = if (mediaType.contains("lxc")) "lxc" else "oci"
            recordedLayers.add("$type:${layer.name}:$mediaType")
            openLayerStream(layer, mediaType).use {
                tarStreamExtractor.extract(it, staging, handleWhiteouts = true)
            }
        }
        val info = try {
            ociRegistryClient.pull(
                distribution,
                route,
                File(pathManager.cacheDir, "oci_layers"),
                onProgress,
                resetDestination = {
                    recordedLayers.clear()
                    SafeFileTree.delete(staging)
                    staging.mkdirs()
                },
                applyLayer,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (ociFailure: Throwable) {
            if (route == RegistryRoute.OFFICIAL || "@" in distribution.imageReference || !lxcImagesClient.supports(distribution.id)) {
                throw ociFailure
            }
            logger.w(
                "OCI routes exhausted for ${distribution.id}, falling back to TUNA lxc-images " +
                    "minimal rootfs (不含 buildpack-deps 工具链)",
                ociFailure,
            )
            recordedLayers.clear()
            SafeFileTree.delete(staging)
            staging.mkdirs()
            val version = lxcImagesClient.pull(
                distribution,
                File(pathManager.cacheDir, "lxc_images"),
                onProgress,
                applyLayer,
            )
            OciRegistryClient.ImageInfo(version, "lxc-$version")
        }
        if (recordedLayers.isNotEmpty()) {
            runCatching {
                pathManager.metadataDir(distroId).mkdirs()
                pathManager.distroLayersFile(distroId).writeText(recordedLayers.joinToString("\n") + "\n")
            }
        }
        return info
    }

    private fun replaceRootfs(distroId: String, staging: File, retainBackup: Boolean) {
        pendingUpdateBackup = upgradeTx.swapRootfs(distroId, staging, retainBackup)
    }

    private fun preserveUserDirectories(oldRootfs: File, newRootfs: File) {
        // 只保留 /root：/opt/taixu 是 PRoot bind 挂载（宿主 opt），拷进 rootfs 既无意义又会被整体替换覆盖。
        listOf("root").forEach { relative ->
            val source = File(oldRootfs, relative)
            if (source.exists()) {
                val target = File(newRootfs, relative)
                SafeFileTree.delete(target)
                SafeFileTree.copy(source, target)
            }
        }
    }

    private fun markInstalled(distroId: String, image: OciRegistryClient.ImageInfo) {
        upgradeTx.commit(distroId, image.version, image.digest)
    }

    private fun openLayerStream(layer: File, mediaType: String): java.io.InputStream = when {
        mediaType.contains("zstd") -> ZstdInputStream(layer.inputStream().buffered())
        mediaType.contains("gzip") -> GZIPInputStream(layer.inputStream().buffered())
        mediaType.contains("xz") -> ParallelXzInputStream.open(layer)
        else -> layer.inputStream().buffered()
    }

    private fun failure(prefix: String, throwable: Throwable): AppResult<File> = AppResult.Failure(
        AppError(ErrorCode.INSTALLATION_FAILED, "$prefix：${throwable.message ?: "未知错误"}", throwable),
    )
}
