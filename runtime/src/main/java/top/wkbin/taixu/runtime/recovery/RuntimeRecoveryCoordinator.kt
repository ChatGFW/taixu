package top.wkbin.taixu.runtime.recovery

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.RuntimeSafeModePolicy
import top.wkbin.taixu.runtime.RuntimeSafeModeTracker
import top.wkbin.taixu.runtime.SafeModeSnapshot
import top.wkbin.taixu.runtime.SafeModeState
import top.wkbin.taixu.runtime.diagnostics.DiagnosticsEvidenceStore
import top.wkbin.taixu.runtime.diagnostics.EvidenceKind
import top.wkbin.taixu.runtime.proot.ProotL2sMigrator
import top.wkbin.taixu.runtime.proot.ProotProcessReaper
import top.wkbin.taixu.runtime.proot.ProotTempFilesCleaner

data class RuntimeRecoveryReport(
    val distroId: String,
    val safeMode: SafeModeSnapshot,
    val lkgDrift: LkgDriftReport?,
    val hazards: List<RuntimePreflightScanner.StartupHazard>,
    val l2sSummary: ProotL2sMigrator.StoreSummary,
    val recentErrorCount: Int,
    val recentStageCount: Int,
    val recommendations: List<String>,
)

/**
 * 太墟运行时自愈与可靠性协调中心。
 *
 * 将 PRoot 进程归属精确回收（[ProotProcessReaper]）、`--link2symlink` 伪硬链物化（[ProotL2sMigrator]）、
 * 启动高危文件预检隔离（[RuntimePreflightScanner]）、LKG 健康基线（[RuntimeLkgSnapshotStore]）、
 * SafeMode 状态机（[RuntimeSafeModeTracker]）与无内容诊断环形库（[DiagnosticsEvidenceStore]）
 * 统一编排进同一套运行时运维总线。
 */
class RuntimeRecoveryCoordinator(
    private val pathManager: RuntimePathManager,
    private val safeModeTracker: RuntimeSafeModeTracker,
    private val lkgStore: RuntimeLkgSnapshotStore,
    private val processReaper: ProotProcessReaper,
    private val logger: AppLogger,
) {
    val evidenceStore: DiagnosticsEvidenceStore =
        DiagnosticsEvidenceStore(File(pathManager.logsDir, "evidence"))

    init {
        safeModeTracker.attachEvidenceStore(evidenceStore)
    }

    fun recordStage(
        stage: String,
        backend: String = "proot",
        code: Int? = null,
    ) {
        if (stage !in DiagnosticsEvidenceStore.STAGES) return
        val safeBackend = backend.takeIf { it in DiagnosticsEvidenceStore.BACKENDS } ?: "unknown"
        runCatching {
            val fields = buildMap<String, Any?> {
                put("stage", stage)
                put("backend", safeBackend)
                if (code != null) put("code", code)
            }
            evidenceStore.append(EvidenceKind.RUNTIME_STAGES, fields)
        }
    }

    fun recordError(
        source: String,
        throwable: Throwable,
    ) {
        val safeSource = source.takeIf { it in DiagnosticsEvidenceStore.ERROR_SOURCES } ?: "runtime"
        val rawType = throwable.javaClass.simpleName
        val errorType = rawType.takeIf { it in DiagnosticsEvidenceStore.ERROR_TYPES } ?: "OtherError"
        val rawStack = StringWriter().also { sw -> throwable.printStackTrace(PrintWriter(sw)) }.toString()
        runCatching {
            evidenceStore.append(
                EvidenceKind.APP_ERRORS,
                mapOf(
                    "source" to safeSource,
                    "errorType" to errorType,
                    "stack" to rawStack,
                ),
            )
        }
    }

    fun reapOrphanedProot(
        distroId: String,
        allowObservationGap: Boolean = true,
    ): ProotProcessReaper.ReapResult {
        val safeId = distroId.lowercase().trim()
        recordStage("stopping")
        val result = processReaper.reapDistro(
            rootfsDir = pathManager.rootfsDir(safeId),
            tmpDir = pathManager.tmpDir,
            allowObservationGap = allowObservationGap,
        )
        if (result.canPruneTemp) {
            ProotTempFilesCleaner.prune(pathManager.tmpDir)
        }
        if (result.signaledPids.isNotEmpty()) {
            logger.i("Reaped ${result.signaledPids.size} orphaned PRoot process(es) for distro $safeId")
        }
        return result
    }

    fun reapAllOrphanedProot(allowObservationGap: Boolean = true): ProotProcessReaper.ReapResult {
        recordStage("stopping")
        val result = processReaper.reapAllDistros(
            distrosDir = pathManager.distrosDir,
            tmpDir = pathManager.tmpDir,
            allowObservationGap = allowObservationGap,
        )
        if (result.canPruneTemp) {
            ProotTempFilesCleaner.prune(pathManager.tmpDir)
        }
        return result
    }

    /**
     * 在切换后端或执行 RootFS 免 PRoot 修复前，确保目标发行版无残留 PRoot 进程后再物化 `.l2s`。
     */
    fun prepareForBackendSwitch(
        distroId: String,
        materializeL2s: Boolean = true,
        flush: () -> Unit = {},
    ): AppResult<ProotL2sMigrator.Result> {
        val safeId = distroId.lowercase().trim()
        recordStage("recovering")
        val reap = reapOrphanedProot(safeId, allowObservationGap = true)
        if (reap.ownedRemaining) {
            return AppResult.Failure(
                AppError(
                    ErrorCode.CONFLICT,
                    "仍有 ${reap.signaledPids.size} 个关联 PRoot 进程未能退出，请稍后重试切换",
                ),
            )
        }
        if (!materializeL2s) {
            return AppResult.Success(ProotL2sMigrator.Result.Done(0, 0, 0L))
        }
        return runCatching {
            val result = ProotL2sMigrator(
                rootfs = pathManager.rootfsDir(safeId),
                flush = flush,
                guestBinds = DEFAULT_GUEST_BINDS,
            ).run()
            if (result is ProotL2sMigrator.Result.NotEnoughSpace) {
                AppResult.Failure(
                    AppError(
                        ErrorCode.INSUFFICIENT_STORAGE,
                        "物化 PRoot 硬链接需要 ${result.needBytes shr 20} MB + 128 MB 预留空间，当前仅剩 ${result.freeBytes shr 20} MB",
                    ),
                )
            } else {
                AppResult.Success(result)
            }
        }.getOrElse { error ->
            recordError("runtime", error)
            AppResult.Failure(AppError(ErrorCode.IO, error.message ?: "物化 PRoot 硬链接失败", error))
        }
    }

    fun quarantineStartupHazards(
        distroId: String,
        guestPaths: List<String>,
        stamp: String = System.currentTimeMillis().toString(),
    ): RuntimePreflightScanner.QuarantineResult {
        val safeId = distroId.lowercase().trim()
        recordStage("recovering")
        return RuntimePreflightScanner.quarantine(
            rootfsDir = pathManager.rootfsDir(safeId),
            homeDir = pathManager.homeDir(safeId),
            optDir = pathManager.taixuRootDir(safeId),
            guestPaths = guestPaths,
            stamp = stamp,
        )
    }

    fun recordHealthyBoot(
        distroId: String,
        upMs: Long = RuntimeSafeModePolicy.HEALTHY_WINDOW_MS,
    ): DistroLkgSnapshot? {
        val safeId = distroId.lowercase().trim()
        val before = safeModeTracker.snapshot.value.state
        val after = if (before == SafeModeState.PROBATION) {
            safeModeTracker.onHealthyElapsed(upMs).state
        } else {
            before
        }
        recordStage("running", code = 0)
        return lkgStore.pinIfHealthy(safeId, inSafeMode = after == SafeModeState.ON)
    }

    fun diagnose(distroId: String): RuntimeRecoveryReport {
        val safeId = distroId.lowercase().trim()
        val rootfs = pathManager.rootfsDir(safeId)
        val hazards = RuntimePreflightScanner.scan(
            rootfsDir = rootfs,
            homeDir = pathManager.homeDir(safeId),
            optDir = pathManager.taixuRootDir(safeId),
        )
        val l2sSummary = ProotL2sMigrator.inspectStore(rootfs)
        val safeMode = safeModeTracker.snapshot.value
        val lkgDrift = lkgStore.diffAgainstLkg(safeId)
        val recentErrors = runCatching { evidenceStore.read(EvidenceKind.APP_ERRORS).size }.getOrDefault(0)
        val recentStages = runCatching { evidenceStore.read(EvidenceKind.RUNTIME_STAGES).size }.getOrDefault(0)

        val recommendations = buildList {
            if (safeMode.state == SafeModeState.ON) {
                add("当前处于沙箱救援模式（连续失败 ${safeMode.strikes} 次），排查后可尝试退出并进入观察期")
            }
            hazards.forEach { hazard ->
                add("高危配置 ${hazard.guestPath}（${hazard.kind}）：${hazard.detail}")
            }
            if (l2sSummary.present && !l2sSummary.isSymlinkHazard && l2sSummary.entryCount > 0) {
                add("检测到 ${l2sSummary.entryCount} 个 PRoot .l2s 伪硬链缓存项，切换到原生/Direct 后端前建议先物化")
            }
            if (lkgDrift?.modifiedProfiles?.isNotEmpty() == true) {
                add("自上次健康运行以来启动配置已变更：${lkgDrift.modifiedProfiles.joinToString("、")}")
            }
        }

        return RuntimeRecoveryReport(
            distroId = safeId,
            safeMode = safeMode,
            lkgDrift = lkgDrift,
            hazards = hazards,
            l2sSummary = l2sSummary,
            recentErrorCount = recentErrors,
            recentStageCount = recentStages,
            recommendations = recommendations,
        )
    }

    private companion object {
        val DEFAULT_GUEST_BINDS = listOf(
            "/workspace", "/root", "/opt/taixu", "/tmp", "/attachments", "/sdcard", "/storage",
        )
    }
}
