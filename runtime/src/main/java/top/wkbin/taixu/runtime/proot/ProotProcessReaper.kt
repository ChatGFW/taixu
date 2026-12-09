package top.wkbin.taixu.runtime.proot

import android.os.Process as AndroidProcess
import android.system.Os
import java.io.File
import top.wkbin.taixu.core.common.logging.AppLogger

fun interface ProotSignalSender {
    fun sendSignal(record: ProotProcessRecord, signal: Int, expectedUid: Int): Boolean
}

object OsProotSignalSender : ProotSignalSender {
    override fun sendSignal(record: ProotProcessRecord, signal: Int, expectedUid: Int): Boolean =
        runCatching {
            val current = ProotProcessOwnership.parseStat(File("/proc/${record.pid}/stat").readText())
                ?: return false
            if (current.second != record.startTimeTicks) return false
            if (Os.stat("/proc/${record.pid}").st_uid != expectedUid) return false
            Os.kill(record.pid, signal)
            true
        }.getOrDefault(false)
}

/**
 * 基于 [ProotProcessOwnership] 的按发行版孤儿 PRoot 进程树精准回收器（净室移植自 dsh-Go `DshProcess.reapStrays`）。
 *
 * - 只回收归属于目标 `rootfs` 边界（环境变量标记、`cwd`、`argv` 及其后代）的同 UID 进程，不误伤其他发行版；
 * - 发信号前再次校验 `/proc/<pid>/stat` 的 `startTimeTicks` 与 UID，防 PID 复用误杀；
 * - 首轮对 `proot` tracer 发 `SIGQUIT` 促使其清理 tracee，其余或次轮仍存活者升级为 `SIGKILL`；
 * - 全程使用单调时钟差值 `(nanoTime() - startNanos) >= budgetNanos`，兼容负起始 `System.nanoTime()`。
 */
class ProotProcessReaper internal constructor(
    private val logger: AppLogger?,
    private val reader: ProotProcessReader,
    private val signalSender: ProotSignalSender,
    private val uidProvider: () -> Int,
    private val pidProvider: () -> Int,
    private val nanoTime: () -> Long,
    private val sleepMs: (Long) -> Unit,
    private val deadlineMs: Long,
    private val pollIntervalMs: Long,
) {
    constructor(logger: AppLogger? = null) : this(
        logger = logger,
        reader = ProcFsProcessReader,
        signalSender = OsProotSignalSender,
        uidProvider = { AndroidProcess.myUid() },
        pidProvider = { AndroidProcess.myPid() },
        nanoTime = System::nanoTime,
        sleepMs = Thread::sleep,
        deadlineMs = DEFAULT_DEADLINE_MS,
        pollIntervalMs = DEFAULT_POLL_INTERVAL_MS,
    )

    data class ReapResult(
        val complete: Boolean,
        val ownedRemaining: Boolean,
        val signaledPids: Set<Int> = emptySet(),
        val uncertainCount: Int = 0,
        val enumerationFailed: Boolean = false,
        val canPruneTemp: Boolean = false,
    )

    fun reapDistro(
        rootfsDir: File,
        tmpDir: File? = null,
        allowObservationGap: Boolean = false,
    ): ReapResult {
        val myUid = uidProvider()
        val myPid = pidProvider()
        val canonicalRoot = runCatching { rootfsDir.canonicalPath }.getOrElse { rootfsDir.absolutePath }
        val roots = setOf(rootfsDir.absolutePath, canonicalRoot)
        val tracker = ProotProcessOwnership.cleanupTracker(canonicalRoot, myUid)

        synchronized(tracker) {
            val startNanos = nanoTime()
            val budgetNanos = deadlineMs * 1_000_000L
            val signaled = linkedSetOf<Int>()
            var firstPass = true

            while (true) {
                val snapshot = ProotProcessOwnership.scan(reader, myUid, myPid, tracker.known.keys)
                pruneTracker(tracker, snapshot)

                val owned = ProotProcessOwnership.owned(snapshot.records, roots, myPid, tracker.known)
                owned.forEach { tracker.known[it.pid] = it.startTimeTicks }
                val ownedRemaining = owned.isNotEmpty() || tracker.known.isNotEmpty()

                if (!ownedRemaining && snapshot.fullyObserved) {
                    val tempRoot = tmpDir?.absolutePath
                    val canPruneTemp = tempRoot != null && snapshot.records.none {
                        it.isProot || it.markerRoot != null || ProotProcessOwnership.within(it.cwd, tempRoot)
                    }
                    return ReapResult(
                        complete = true,
                        ownedRemaining = false,
                        signaledPids = signaled.toSet(),
                        uncertainCount = 0,
                        enumerationFailed = false,
                        canPruneTemp = canPruneTemp,
                    )
                }

                for (record in owned) {
                    val signal = if (record.isProot && firstPass) SIGNAL_SIGQUIT else SIGNAL_SIGKILL
                    if (signalSender.sendSignal(record, signal, myUid)) {
                        signaled += record.pid
                    }
                }
                firstPass = false

                val timedOut = (nanoTime() - startNanos) >= budgetNanos
                if ((!ownedRemaining && allowObservationGap) || timedOut) {
                    if (ownedRemaining || !allowObservationGap) {
                        logger?.w(
                            "PRoot reap incomplete for $canonicalRoot: owned=${owned.size}, " +
                                "tracked=${tracker.known.size}, uncertain=${snapshot.uncertain.size}, " +
                                "enumFailed=${snapshot.enumerationFailed}",
                        )
                    }
                    return ReapResult(
                        complete = false,
                        ownedRemaining = ownedRemaining,
                        signaledPids = signaled.toSet(),
                        uncertainCount = snapshot.uncertain.size,
                        enumerationFailed = snapshot.enumerationFailed,
                        canPruneTemp = false,
                    )
                }
                if (pollIntervalMs > 0L) {
                    sleepMs(pollIntervalMs)
                }
            }
        }
    }

    fun reapAllDistros(
        distrosDir: File,
        tmpDir: File? = null,
        allowObservationGap: Boolean = false,
    ): ReapResult {
        val distroDirs = distrosDir.listFiles().orEmpty().filter { it.isDirectory }
        if (distroDirs.isEmpty()) {
            return ReapResult(complete = true, ownedRemaining = false, canPruneTemp = tmpDir != null)
        }
        var allComplete = true
        var anyOwnedRemaining = false
        val allSignaled = linkedSetOf<Int>()
        var maxUncertain = 0
        var anyEnumFailed = false
        var allCanPruneTemp = tmpDir != null

        for (distroDir in distroDirs) {
            val rootfs = File(distroDir, "rootfs")
            val result = reapDistro(rootfs, tmpDir = tmpDir, allowObservationGap = allowObservationGap)
            allComplete = allComplete && result.complete
            anyOwnedRemaining = anyOwnedRemaining || result.ownedRemaining
            allSignaled += result.signaledPids
            maxUncertain = maxOf(maxUncertain, result.uncertainCount)
            anyEnumFailed = anyEnumFailed || result.enumerationFailed
            allCanPruneTemp = allCanPruneTemp && result.canPruneTemp
        }
        return ReapResult(
            complete = allComplete,
            ownedRemaining = anyOwnedRemaining,
            signaledPids = allSignaled.toSet(),
            uncertainCount = maxUncertain,
            enumerationFailed = anyEnumFailed,
            canPruneTemp = allComplete && allCanPruneTemp,
        )
    }

    private fun pruneTracker(tracker: RootfsCleanupTracker, snapshot: ProotProcessSnapshot) {
        snapshot.retired.forEach { tracker.known.remove(it) }
        for (record in snapshot.records) {
            val recordedTicks = tracker.known[record.pid]
            if (recordedTicks != null && recordedTicks != record.startTimeTicks) {
                tracker.known.remove(record.pid)
            }
        }
    }

    companion object {
        const val SIGNAL_SIGQUIT = 3
        const val SIGNAL_SIGKILL = 9
        private const val DEFAULT_DEADLINE_MS = 2_000L
        private const val DEFAULT_POLL_INTERVAL_MS = 25L

        internal fun forTesting(
            reader: ProotProcessReader,
            signalSender: ProotSignalSender,
            uidProvider: () -> Int,
            pidProvider: () -> Int,
            nanoTime: () -> Long = System::nanoTime,
            sleepMs: (Long) -> Unit = {},
            deadlineMs: Long = 2_000L,
            pollIntervalMs: Long = 25L,
            logger: AppLogger? = null,
        ): ProotProcessReaper = ProotProcessReaper(
            logger = logger,
            reader = reader,
            signalSender = signalSender,
            uidProvider = uidProvider,
            pidProvider = pidProvider,
            nanoTime = nanoTime,
            sleepMs = sleepMs,
            deadlineMs = deadlineMs,
            pollIntervalMs = pollIntervalMs,
        )
    }
}
