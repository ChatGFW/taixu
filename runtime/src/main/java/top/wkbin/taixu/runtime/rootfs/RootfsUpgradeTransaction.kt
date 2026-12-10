package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import top.wkbin.taixu.core.common.files.SafeFileTree
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.runtime.RuntimePathManager

/**
 * RootFS 原子升级事务管理（支持阶段化日志与 `fsync` 落盘恢复）。
 *
 * 将升级生命周期划分为 `PREPARING -> SWAPPED -> COMMITTED` 三个持久状态点：
 * - `PREPARING` 中断：尚未替换线上目录，清理 `staging` 并保留现有 RootFS；
 * - `SWAPPED` 中断：已切换新包但尚未通过健康校验与提交，自动回滚 `rootfs.previous`；
 * - `COMMITTED` 中断：新版本已写入已安装清单，只继续清理残余备份，绝不误回滚。
 */
internal class RootfsUpgradeTransaction(
    private val pathManager: RuntimePathManager,
    private val logger: AppLogger,
) {
    enum class Phase(val wire: String) {
        PREPARING("preparing"),
        SWAPPED("swapped"),
        COMMITTED("committed");

        companion object {
            fun parse(wire: String?): Phase? = entries.firstOrNull { it.wire == wire }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun beginPreparing(distroId: String) {
        writePhase(distroId, Phase.PREPARING, version = null, digest = null)
    }
    /**
     * 删除失败不致命：旧目录里可能存在 \.l2s 等 000 权限占位链，删除会抛错。
     * 失败时改为重命名隔离（带时间戳后缀），避免整条升级流程被残留目录阻断。
     */
    private fun deleteOrRename(file: File) {
        runCatching { SafeFileTree.delete(file) }.onFailure {
            if (!file.renameTo(File(file.parentFile, file.name + "." + System.currentTimeMillis()))) throw it
        }
    }

    fun swapRootfs(
        distroId: String,
        staging: File,
        retainBackup: Boolean,
        version: String? = null,
        digest: String? = null,
    ): File? {
        val rootfs = pathManager.rootfsDir(distroId)
        val backup = pathManager.rootfsPreviousDir(distroId)
        deleteOrRename(backup)
        if (rootfs.exists() && !rootfs.renameTo(backup)) error("无法暂存旧 RootFS")
        syncDirectory(rootfs.parentFile)
        if (!staging.renameTo(rootfs)) {
            if (!backup.renameTo(rootfs)) {
                logger.e("RootFS: 启用新版本失败，且恢复旧版本也失败（旧版本保留在 ${backup.path}）")
                error("无法启用新 RootFS，且恢复失败（旧版本保留在 ${backup.path}）")
            }
            syncDirectory(rootfs.parentFile)
            error("无法启用新 RootFS")
        }
        syncDirectory(rootfs.parentFile)
        if (retainBackup) {
            writePhase(distroId, Phase.SWAPPED, version, digest)
            writeAtomicSynced(
                pathManager.rootfsUpdatePendingMarker(distroId),
                "rootfs-version=${version.orEmpty()}\nrootfs-digest=${digest.orEmpty()}\n",
            )
            return backup
        }
        writePhase(distroId, Phase.COMMITTED, version, digest)
        deleteOrRename(backup)
        txFile(distroId).delete()
        return null
    }

    fun commit(distroId: String, version: String, digest: String) {
        pathManager.metadataDir(distroId).mkdirs()
        writePhase(distroId, Phase.COMMITTED, version, digest)
        writeAtomicSynced(
            pathManager.rootfsInstalledMarker(distroId),
            "rootfs-version=$version\nrootfs-digest=$digest\n",
        )
        pathManager.invalidateInstalledDistrosCache()
        val backup = pathManager.rootfsPreviousDir(distroId)
        if (backup.exists()) deleteOrRename(backup)
        pathManager.invalidateDistroSizeCache(distroId)
        pathManager.rootfsUpdatePendingMarker(distroId).delete()
        txFile(distroId).delete()
    }

    fun rollback(distroId: String): Boolean {
        val backup = pathManager.rootfsPreviousDir(distroId).takeIf { it.exists() } ?: return false
        val rootfs = pathManager.rootfsDir(distroId)
        if (rootfs.exists()) {
            val broken = File(rootfs.parentFile, "rootfs.broken.${System.currentTimeMillis()}")
            deleteOrRename(broken)
            if (!rootfs.renameTo(broken)) {
                throw IllegalStateException("无法移开当前 RootFS（旧版本保留在 ${backup.path}）")
            }
            if (!backup.renameTo(rootfs)) {
                runCatching { broken.renameTo(rootfs) }
                throw IllegalStateException("无法恢复旧 RootFS（旧版本保留在 ${backup.path}）")
            }
            syncDirectory(rootfs.parentFile)
            deleteOrRename(broken)
        } else {
            check(backup.renameTo(rootfs)) { "无法恢复旧 RootFS（旧版本保留在 ${backup.path}）" }
            syncDirectory(rootfs.parentFile)
        }
        pathManager.invalidateDistroSizeCache(distroId)
        pathManager.rootfsUpdatePendingMarker(distroId).delete()
        txFile(distroId).delete()
        return true
    }

    fun recoverIfInterrupted(distroId: String) {
        val phase = readPhase(distroId)
        val backup = pathManager.rootfsPreviousDir(distroId)
        when (phase) {
            Phase.PREPARING -> {
                SafeFileTree.delete(pathManager.stagingRootfsDir(distroId))
                txFile(distroId).delete()
            }
            Phase.COMMITTED -> {
                if (backup.exists()) deleteOrRename(backup)
                pathManager.rootfsUpdatePendingMarker(distroId).delete()
                txFile(distroId).delete()
            }
            Phase.SWAPPED, null -> {
                if (!backup.exists()) {
                    pathManager.rootfsUpdatePendingMarker(distroId).delete()
                    txFile(distroId).delete()
                    return
                }
                rollback(distroId)
                logger.w("Recovered previous RootFS after an interrupted update for $distroId")
            }
        }
    }

    fun writeAtomicSynced(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        syncDirectory(target.parentFile)
    }

    private fun writePhase(distroId: String, phase: Phase, version: String?, digest: String?) {
        val obj = buildJsonObject {
            put("phase", phase.wire)
            version?.let { put("version", it) }
            digest?.let { put("digest", it) }
        }
        writeAtomicSynced(txFile(distroId), json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), obj))
    }

    private fun readPhase(distroId: String): Phase? {
        val file = txFile(distroId)
        if (!file.isFile) return null
        return runCatching {
            val obj = json.parseToJsonElement(file.readText()).jsonObject
            Phase.parse(obj["phase"]?.jsonPrimitive?.contentOrNull)
        }.getOrNull()
    }

    private fun txFile(distroId: String): File = File(pathManager.metadataDir(distroId), "rootfs.tx.json")

    private fun syncDirectory(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        runCatching {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
    }
}
