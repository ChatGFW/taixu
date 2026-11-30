package top.wkbin.taixu.runtime.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.core.model.ExecutionMode
import top.wkbin.taixu.runtime.bridge.adb.EmbeddedAdbManager
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
import top.wkbin.taixu.runtime.privilege.ShizukuHostServiceClient

/**
 * 太墟特权自更新与持久化校验协调器。
 *
 * 1. 先校验包名、签名指纹一致、versionCode 防降级与 `arm64-v8a` ABI；
 * 2. 在私有 `filesDir/self-update-v1` 目录创建只读且 `fsync` 落盘的不可变快照并计算 SHA-256；
 * 3. 调用特权通道（Root / Shizuku FD / 无线 ADB）前同步 `commit()` 写入事务凭证；
 * 4. 安装完成或进程重启恢复后，对照真实已安装 APK 进行 `reconcile()` 核账，无特权时回退系统安装器。
 */
class PrivilegedSelfUpdater(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
    private val shizukuClient: ShizukuHostServiceClient,
    private val adbManager: EmbeddedAdbManager,
    private val inspector: SelfUpdateApkInspector = SelfUpdateApkInspector(context),
) {
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val mutex = Mutex()
    private val _pending = MutableStateFlow(loadPending())
    val pending: StateFlow<SelfUpdatePendingRecord> = _pending.asStateFlow()

    suspend fun installVerified(
        apkFile: File,
        expectedSha256: String? = null,
        allowSameVersion: Boolean = false,
        systemFallback: (File) -> Unit,
    ): Result<SelfUpdateOutcome> = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val candidate = inspector.inspectCandidate(apkFile)
                val current = inspector.installedSnapshot()
                SelfUpdatePolicy.validateCandidate(
                    candidate = candidate,
                    installed = current.identity,
                    expectedAbi = SelfUpdatePolicy.REQUIRED_ABI,
                    allowSameVersion = allowSameVersion,
                )

                val (snapshotFile, actualSha256, sizeBytes) = sealSnapshot(apkFile)
                try {
                    if (!expectedSha256.isNullOrBlank()) {
                        SelfUpdatePolicy.validateCandidate(
                            candidate = candidate,
                            installed = current.identity,
                            expectedAbi = SelfUpdatePolicy.REQUIRED_ABI,
                            expectedSha256 = expectedSha256,
                            actualSha256 = actualSha256,
                            allowSameVersion = allowSameVersion,
                        )
                    }
                    val channel = selectChannel()
                    if (channel == SelfUpdateChannel.SYSTEM_INSTALLER) {
                        snapshotFile.delete()
                        withContext(Dispatchers.Main) { systemFallback(apkFile) }
                        return@runCatching SelfUpdateOutcome(
                            submitted = true,
                            installedImmediately = false,
                            reconcileState = SelfUpdateReconcileState.NONE,
                            channel = SelfUpdateChannel.SYSTEM_INSTALLER,
                            sha256 = actualSha256,
                            versionCode = candidate.versionCode,
                            message = "已完成签名与 SHA-256 校验，已调起系统安装器",
                            fallbackToSystemInstaller = true,
                        )
                    }

                    val requestId = UUID.randomUUID().toString()
                    val committed = persistPending(
                        SelfUpdatePendingRecord(
                            requestId = requestId,
                            state = SelfUpdateReconcileState.PENDING,
                            channel = channel,
                            versionCode = candidate.versionCode,
                            sha256 = actualSha256,
                            signers = candidate.signers,
                            sizeBytes = sizeBytes,
                        ),
                    )
                    if (!committed) {
                        throw SelfUpdateException("persistenceFailed", "无法持久化更新事务凭证，已中止安装")
                    }

                    val userId = Process.myUid() / 100_000
                    val (ok, errMsg) = executePrivilegedInstall(channel, snapshotFile, sizeBytes, userId)
                    val reconciled = reconcileLocked(inFlight = false, failureMessage = if (ok) null else errMsg)
                    if (ok || reconciled.state == SelfUpdateReconcileState.INSTALLED ||
                        reconciled.state == SelfUpdateReconcileState.SUPERSEDED
                    ) {
                        SelfUpdateOutcome(
                            submitted = true,
                            installedImmediately = true,
                            reconcileState = reconciled.state,
                            channel = channel,
                            sha256 = actualSha256,
                            versionCode = candidate.versionCode,
                            message = "已通过 ${channel.wire} 完成校验并安装（v${candidate.versionCode}）",
                        )
                    } else {
                        SelfUpdateOutcome(
                            submitted = true,
                            installedImmediately = false,
                            reconcileState = reconciled.state,
                            channel = channel,
                            sha256 = actualSha256,
                            versionCode = candidate.versionCode,
                            message = errMsg ?: "特权安装未返回成功回执，状态已记为 ${reconciled.state.wire}",
                        )
                    }
                } finally {
                    snapshotFile.delete()
                }
            }
        }
    }

    suspend fun reconcile(): SelfUpdatePendingRecord = mutex.withLock {
        withContext(Dispatchers.IO) { reconcileLocked(inFlight = false, failureMessage = null) }
    }

    suspend fun acknowledge() = mutex.withLock {
        withContext(Dispatchers.IO) {
            prefs.edit().clear().commit()
            _pending.value = loadPending()
            cleanupOrphanSnapshots()
        }
    }

    private suspend fun selectChannel(): SelfUpdateChannel {
        val info = privilegeManager.getPrivilegeInfo()
        if (info.mode == ExecutionMode.ROOT && info.modeActive) {
            return SelfUpdateChannel.ROOT
        }
        val shizukuReady = runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if ((info.mode == ExecutionMode.SHIZUKU && info.modeActive) || shizukuReady) {
            return SelfUpdateChannel.SHIZUKU
        }
        if (adbManager.connect().isSuccess) {
            return SelfUpdateChannel.WIRELESS_ADB
        }
        return SelfUpdateChannel.SYSTEM_INSTALLER
    }

    private suspend fun executePrivilegedInstall(
        channel: SelfUpdateChannel,
        snapshot: File,
        sizeBytes: Long,
        userId: Int,
    ): Pair<Boolean, String?> = when (channel) {
        SelfUpdateChannel.SHIZUKU -> {
            val res = shizukuClient.installApk(snapshot, sizeBytes, userId)
            val text = res.stdout.ifBlank { res.stderr }
            SelfUpdatePolicy.interpretPmOutput(text, res.exitCode)
        }
        SelfUpdateChannel.ROOT -> {
            val cmd = "/system/bin/cmd package install -r --user $userId -S $sizeBytes - < ${ShellQuote.of(snapshot.absolutePath)}"
            val res = privilegeManager.executeShellCommand(cmd)
            val text = res.stdout.ifBlank { res.stderr }
            SelfUpdatePolicy.interpretPmOutput(text, res.exitCode)
        }
        SelfUpdateChannel.WIRELESS_ADB -> {
            adbManager.installApk(snapshot).fold(
                onSuccess = { true to null },
                onFailure = { false to (it.message ?: "无线 ADB 安装失败") },
            )
        }
        SelfUpdateChannel.SYSTEM_INSTALLER -> false to "未启用特权通道"
    }

    private fun reconcileLocked(inFlight: Boolean, failureMessage: String?): SelfUpdatePendingRecord {
        val current = loadPending()
        if (current.state == SelfUpdateReconcileState.NONE) return current
        val nextRecord = runCatching {
            val actual = inspector.installedSnapshot()
            val candidateFile = actual.sourceApk.takeIf { actual.identity.versionCode == current.versionCode }
            val installedSize = candidateFile?.length()
            val canReuse = SelfUpdatePolicy.canReuseInstalledReceipt(
                current, actual.identity, installedSize, actual.lastUpdateTime,
            )
            val installedHash = if (canReuse) null else candidateFile?.inputStream()?.use(SelfUpdatePolicy::hashStream)
            val state = SelfUpdatePolicy.reconcileState(
                pending = current.copy(
                    state = if (failureMessage != null && current.state == SelfUpdateReconcileState.PENDING) {
                        SelfUpdateReconcileState.FAILED
                    } else current.state,
                ),
                installed = actual.identity,
                installedSize = installedSize,
                installedHash = installedHash,
                inFlight = inFlight,
                lastUpdateTime = actual.lastUpdateTime,
            )
            current.copy(
                state = state,
                verifiedLastUpdateTime = if (state == SelfUpdateReconcileState.INSTALLED) {
                    actual.lastUpdateTime.coerceAtLeast(0L)
                } else 0L,
                errorMessage = when (state) {
                    SelfUpdateReconcileState.FAILED -> failureMessage ?: current.errorMessage
                    SelfUpdateReconcileState.UNKNOWN -> failureMessage ?: "安装状态未知，请在设置中核对版本"
                    else -> null
                },
            )
        }.getOrDefault(current.copy(state = SelfUpdateReconcileState.UNKNOWN, errorMessage = failureMessage))
        persistPending(nextRecord)
        if (nextRecord.state == SelfUpdateReconcileState.INSTALLED ||
            nextRecord.state == SelfUpdateReconcileState.SUPERSEDED
        ) {
            cleanupOrphanSnapshots()
        }
        return nextRecord
    }

    private fun sealSnapshot(source: File): Triple<File, String, Long> {
        val dir = File(context.filesDir, SNAPSHOT_DIR).apply { mkdirs() }
        val target = File(dir, "${UUID.randomUUID()}.apk")
        val size = source.length()
        return try {
            val sha256 = FileInputStream(source).use { input ->
                FileOutputStream(target).use { output ->
                    val hash = SelfUpdatePolicy.copyAndHash(input, output, size)
                    output.fd.sync()
                    hash
                }
            }
            target.setReadOnly()
            Triple(target, sha256, size)
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    private fun cleanupOrphanSnapshots() {
        val dir = File(context.filesDir, SNAPSHOT_DIR)
        if (!dir.isDirectory) return
        dir.listFiles().orEmpty().filter { it.extension.equals("apk", ignoreCase = true) }.forEach {
            runCatching { it.delete() }
        }
    }

    private fun persistPending(record: SelfUpdatePendingRecord): Boolean {
        _pending.value = record
        return prefs.edit()
            .putString("requestId", record.requestId)
            .putString("state", record.state.wire)
            .putString("channel", record.channel.wire)
            .putLong("versionCode", record.versionCode)
            .putString("sha256", record.sha256)
            .putStringSet("signers", record.signers)
            .putLong("sizeBytes", record.sizeBytes)
            .putLong("verifiedLastUpdateTime", record.verifiedLastUpdateTime)
            .putString("errorMessage", record.errorMessage)
            .commit()
    }

    private fun loadPending(): SelfUpdatePendingRecord {
        val state = SelfUpdateReconcileState.parse(prefs.getString("state", null))
        if (state == SelfUpdateReconcileState.NONE) {
            return SelfUpdatePendingRecord(
                requestId = "",
                state = SelfUpdateReconcileState.NONE,
                channel = SelfUpdateChannel.SYSTEM_INSTALLER,
                versionCode = -1L,
                sha256 = "",
                signers = emptySet(),
                sizeBytes = -1L,
            )
        }
        return SelfUpdatePendingRecord(
            requestId = prefs.getString("requestId", "").orEmpty(),
            state = state,
            channel = SelfUpdateChannel.parse(prefs.getString("channel", null)),
            versionCode = prefs.getLong("versionCode", -1L),
            sha256 = prefs.getString("sha256", "").orEmpty(),
            signers = prefs.getStringSet("signers", emptySet()).orEmpty().toSet(),
            sizeBytes = prefs.getLong("sizeBytes", -1L),
            verifiedLastUpdateTime = prefs.getLong("verifiedLastUpdateTime", 0L),
            errorMessage = prefs.getString("errorMessage", null),
        )
    }

    companion object {
        private const val PREFS_NAME = "taixu_self_update_v1"
        private const val SNAPSHOT_DIR = "self-update-v1"
    }
}
