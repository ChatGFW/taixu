package top.wkbin.taixu.ui.developer

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.datastore.RuntimePreferences
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.RuntimeSafeModeTracker
import top.wkbin.taixu.runtime.SafeModeState
import top.wkbin.taixu.runtime.proot.ProotL2sMigrator
import top.wkbin.taixu.runtime.provider.RootfsMaintenanceState
import top.wkbin.taixu.runtime.recovery.DistroLkgSnapshot
import top.wkbin.taixu.runtime.recovery.RuntimeLkgSnapshotStore
import top.wkbin.taixu.runtime.recovery.RuntimeRecoveryCoordinator
import top.wkbin.taixu.runtime.recovery.RuntimeRecoveryReport
import top.wkbin.taixu.runtime.rootfs.RootfsSnapshotArchive
import top.wkbin.taixu.runtime.rootfs.SnapshotFileInfo

@Immutable
data class RuntimeReliabilityUiState(
    val selectedDistro: String = "ubuntu",
    val installedDistros: List<String> = emptyList(),
    val report: RuntimeRecoveryReport? = null,
    val lkgSnapshot: DistroLkgSnapshot? = null,
    val snapshots: List<SnapshotFileInfo> = emptyList(),
    val maintenanceDistro: String? = null,
    val busy: Boolean = false,
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
)

/**
 * 开发者页「运行时可靠性与容器快照控制台」ViewModel，透出 PRoot 自愈、LKG 基线、
 * `.l2s` 物化与 RootFS 快照导出/恢复/克隆运维能力。
 */
class RuntimeReliabilityViewModel(
    private val recoveryCoordinator: RuntimeRecoveryCoordinator,
    private val safeModeTracker: RuntimeSafeModeTracker,
    private val lkgStore: RuntimeLkgSnapshotStore,
    private val snapshotArchive: RootfsSnapshotArchive,
    private val pathManager: RuntimePathManager,
    private val runtimePreferences: RuntimePreferences,
    private val mcpServers: McpServerRepository? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RuntimeReliabilityUiState())
    val uiState: StateFlow<RuntimeReliabilityUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun selectDistro(distroId: String) {
        val safe = distroId.lowercase().trim()
        if (safe.isBlank()) return
        refresh(explicitDistro = safe)
    }

    fun refresh(explicitDistro: String? = null) {
        viewModelScope.launch {
            val installed = withContext(Dispatchers.IO) { pathManager.listInstalledDistroIds() }
            val prefDistro = runCatching { runtimePreferences.selectedDistribution.first() }.getOrNull()
            val target = explicitDistro
                ?: _uiState.value.selectedDistro.takeIf { it in installed }
                ?: prefDistro?.takeIf { it in installed }
                ?: installed.firstOrNull()
                ?: prefDistro
                ?: "ubuntu"

            val (report, lkg, snapshots) = withContext(Dispatchers.IO) {
                Triple(
                    recoveryCoordinator.diagnose(target),
                    lkgStore.load(target),
                    snapshotArchive.listSnapshots(),
                )
            }
            val appFilesDir = pathManager.baseDir.parentFile ?: pathManager.baseDir
            val maintDistro = withContext(Dispatchers.IO) { RootfsMaintenanceState.activeDistroId(appFilesDir) }
            _uiState.update { state ->
                state.copy(
                    selectedDistro = target,
                    installedDistros = installed,
                    report = report,
                    lkgSnapshot = lkg,
                    snapshots = snapshots,
                    maintenanceDistro = maintDistro,
                )
            }
        }
    }

    fun reapOrphanedProot() = runAction { distro ->
        val res = withContext(Dispatchers.IO) { recoveryCoordinator.reapAllOrphanedProot(allowObservationGap = true) }
        val msg = if (res.signaledPids.isEmpty()) {
            "未发现残留的孤儿 PRoot 进程。"
        } else {
            "已清理 ${res.signaledPids.size} 个孤儿 PRoot 进程（已刷新临时目录）。"
        }
        msg to res.ownedRemaining
    }

    fun materializeL2s() = runAction { distro ->
        when (val res = withContext(Dispatchers.IO) { recoveryCoordinator.prepareForBackendSwitch(distro, materializeL2s = true) }) {
            is AppResult.Success -> when (val value = res.data) {
                is ProotL2sMigrator.Result.Done ->
                    "`.l2s` 物化完成：还原硬链接 ${value.materializedLinks} 条，清理孤立存储 ${value.removedOrphans} 项。" to false
                is ProotL2sMigrator.Result.NotEnoughSpace ->
                    "空间不足（需要 ${value.needBytes shr 20} MB，仅剩 ${value.freeBytes shr 20} MB）。" to true
            }
            is AppResult.Failure -> res.error.message.ifBlank { "物化 `.l2s` 失败" } to true
        }
    }

    fun quarantineAllHazards() = runAction { distro ->
        val hazards = _uiState.value.report?.hazards.orEmpty()
        if (hazards.isEmpty()) return@runAction "当前未检测到高危启动配置项。" to false
        val res = withContext(Dispatchers.IO) {
            recoveryCoordinator.quarantineStartupHazards(distro, hazards.map { it.guestPath })
        }
        val err = res.failure != null
        val msg = buildString {
            append("已隔离 ${res.moved.size} 项高危配置至救援备份")
            res.failure?.let { append("（部分失败：${it.message}）") }
        }
        msg to err
    }

    fun pinLkgNow() = runAction { distro ->
        val pinned = withContext(Dispatchers.IO) {
            lkgStore.pinIfHealthy(distro, inSafeMode = safeModeTracker.snapshot.value.state == SafeModeState.ON)
        }
        if (pinned != null) {
            "已固化当前 ${distro} 健康基线（LKG 工具 ${pinned.installedTools.size} 个）。" to false
        } else {
            "当前处于救援模式，拒绝用故障状态覆盖 LKG 健康基线。" to true
        }
    }

    fun toggleSafeMode(enter: Boolean) = runAction {
        val snap = withContext(Dispatchers.IO) {
            if (enter) safeModeTracker.enterSafeMode() else safeModeTracker.tryExitSafeMode()
        }
        val msg = when (snap.state) {
            SafeModeState.ON -> "已手动启用沙箱救援模式（SafeMode）。"
            SafeModeState.PROBATION -> "已退出救援模式并进入观察期（连续稳定运行 120s 后转正）。"
            SafeModeState.OFF -> "当前已处于正常模式。"
        }
        msg to false
    }

    fun disableThirdPartyMcpAndRecover() = runAction {
        val disabledNames = mutableListOf<String>()
        val repo = mcpServers
        if (repo != null) {
            val all = repo.servers.first()
            all.filter { !it.isBuiltin && it.isEnabled }.forEach { server ->
                repo.setEnabled(server.id, false)
                disabledNames += server.name
            }
        }
        val reap = withContext(Dispatchers.IO) { recoveryCoordinator.reapAllOrphanedProot(allowObservationGap = true) }
        withContext(Dispatchers.IO) { safeModeTracker.enterSafeMode() }
        val msg = if (disabledNames.isEmpty()) {
            "未发现已启用的第三方 MCP 服务（已保留核心内置工具），已清理 ${reap.signaledPids.size} 个残留进程并进入救援模式。"
        } else {
            "已停用 ${disabledNames.size} 个第三方 MCP（${disabledNames.joinToString("、")}），保留核心内置服务并进入救援模式。"
        }
        msg to false
    }

    fun setRootfsMaintenanceMode(context: Context, enable: Boolean) = runAction { distro ->
        val appCtx = context.applicationContext
        val appFilesDir = pathManager.baseDir.parentFile ?: pathManager.baseDir
        val authority = "${appCtx.packageName}.documents"
        if (enable) {
            val rootfs = pathManager.rootfsDir(distro)
            if (!rootfs.isDirectory) {
                return@runAction "发行版「$distro」尚未安装完整，无法开启维护模式。" to true
            }
            val reap = withContext(Dispatchers.IO) { recoveryCoordinator.reapAllOrphanedProot(allowObservationGap = true) }
            withContext(Dispatchers.IO) { RootfsMaintenanceState.enter(appFilesDir, distro) }
            RootfsMaintenanceState.notifyAndRevokeSafGrants(appCtx, authority)
            "已开启「$distro」RootFS 维护模式（清理 ${reap.signaledPids.size} 个进程并锁定启动），可在文件管理器中访问根目录。" to false
        } else {
            withContext(Dispatchers.IO) { RootfsMaintenanceState.exit(appFilesDir) }
            RootfsMaintenanceState.notifyAndRevokeSafGrants(appCtx, authority)
            "已关闭 RootFS 维护模式，外部文件管理器权限已即时撤销，容器恢复可启动状态。" to false
        }
    }

    fun exportSnapshot() = runAction { distro ->
        when (val res = snapshotArchive.exportSnapshot(distro)) {
            is AppResult.Success -> {
                val out = res.data
                val mb = String.format("%.1f", out.archiveBytes.toDouble() / (1024.0 * 1024.0))
                "快照已导出：${out.archiveFile.name}（${mb} MB，${out.manifest.entryCount} 条目）" to false
            }
            is AppResult.Failure -> res.error.message.ifBlank { "导出容器快照失败" } to true
        }
    }

    fun restoreSnapshot(info: SnapshotFileInfo, targetDistro: String) = runAction {
        when (val res = snapshotArchive.importSnapshot(info.file, targetDistro, expectedSha256 = info.expectedSha256)) {
            is AppResult.Success -> "已成功将快照恢复至发行版「${targetDistro}」。" to false
            is AppResult.Failure -> res.error.message.ifBlank { "恢复容器快照失败" } to true
        }
    }

    fun deleteSnapshot(info: SnapshotFileInfo) = runAction {
        val deleted = withContext(Dispatchers.IO) { snapshotArchive.deleteSnapshot(info.file) }
        if (deleted) "已删除快照 ${info.file.name}。" to false else "删除快照失败。" to true
    }

    fun cloneCurrentDistro(targetDistroId: String) = runAction { distro ->
        val safeTarget = targetDistroId.lowercase().trim()
        when (val res = snapshotArchive.cloneDistro(distro, safeTarget, includeHome = true)) {
            is AppResult.Success -> "已将「${distro}」完整克隆为独立沙箱「${safeTarget}」。" to false
            is AppResult.Failure -> res.error.message.ifBlank { "克隆沙箱失败" } to true
        }
    }

    fun exportSnapshotToUri(context: Context, uri: Uri, info: SnapshotFileInfo) = runAction {
        withContext(Dispatchers.IO) {
            val out = context.contentResolver.openOutputStream(uri)
                ?: error("无法写入所选文档位置")
            out.use { dst ->
                info.file.inputStream().buffered().use { src -> src.copyTo(dst) }
            }
        }
        val mb = String.format("%.1f", info.sizeBytes.toDouble() / (1024.0 * 1024.0))
        val shaHint = info.expectedSha256?.take(12)?.let { " · SHA256:$it…" }.orEmpty()
        "已将快照另存到外部存储（${mb} MB$shaHint）。" to false
    }

    fun importSnapshotFromUri(context: Context, uri: Uri, targetDistroId: String) = runAction {
        val safeTarget = targetDistroId.lowercase().trim()
        val tmpFile = File(pathManager.cacheDir, "saf-import-${System.currentTimeMillis()}.tar")
        withContext(Dispatchers.IO) {
            pathManager.cacheDir.mkdirs()
            val input = context.contentResolver.openInputStream(uri)
                ?: error("无法读取所选快照文件")
            input.use { src ->
                tmpFile.outputStream().buffered().use { dst -> src.copyTo(dst) }
            }
        }
        try {
            when (val res = snapshotArchive.importSnapshot(tmpFile, safeTarget)) {
                is AppResult.Success -> "已从外部快照恢复为沙箱「${safeTarget}」。" to false
                is AppResult.Failure -> res.error.message.ifBlank { "导入外部快照失败" } to true
            }
        } finally {
            tmpFile.delete()
        }
    }

    private fun runAction(block: suspend (String) -> Pair<String, Boolean>) {
        if (_uiState.value.busy) return
        val distro = _uiState.value.selectedDistro
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, statusMessage = null) }
            val (msg, err) = runCatching { block(distro) }
                .getOrElse { (it.message ?: "操作执行异常") to true }
            _uiState.update { it.copy(busy = false, statusMessage = msg, statusIsError = err) }
            refresh(explicitDistro = distro)
        }
    }
}
