package top.wkbin.taixu.runtime.virtualdisplay

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 多任务虚拟屏 App 独占调度器与死锁环检测（对照 Mika `ResourceScheduler.awaitApp` 适配）。
 *
 * - 同一包名同时只归属一个会话；
 * - 会话申请被占用包名时，先沿 `session -> waitingPkg -> owner -> ...` 检查是否成环，
 *   一旦成环立即返回 [AcquireResult.DeadlockDetected] 拒绝等待；
 * - 否则挂起等待占用会话释放或超时返回 [AcquireResult.TimedOut]。
 */
class AppExclusiveScheduler {
    sealed interface AcquireResult {
        data object Acquired : AcquireResult
        data class InUseBy(val ownerSessionId: String) : AcquireResult
        data class DeadlockDetected(val cycle: List<String>) : AcquireResult
        data class TimedOut(val ownerSessionId: String) : AcquireResult
    }

    private val lock = Any()
    private val appOwners = HashMap<String, String>() // packageName -> sessionId
    private val sessionApps = HashMap<String, MutableSet<String>>() // sessionId -> packageNames
    private val waitEdges = HashMap<String, String>() // waitingSessionId -> waitingPackageName
    private val waiters = HashMap<String, MutableList<CompletableDeferred<Unit>>>() // packageName -> waiters

    fun tryAcquire(sessionId: String, packageName: String): AcquireResult = synchronized(lock) {
        val pkg = packageName.trim()
        val owner = appOwners[pkg]
        if (owner == null || owner == sessionId) {
            appOwners[pkg] = sessionId
            sessionApps.getOrPut(sessionId) { LinkedHashSet() } += pkg
            AcquireResult.Acquired
        } else {
            AcquireResult.InUseBy(owner)
        }
    }

    suspend fun awaitAndAcquire(
        sessionId: String,
        packageName: String,
        timeoutMs: Long,
    ): AcquireResult {
        val pkg = packageName.trim()
        var signal: CompletableDeferred<Unit>
        val initialOwner: String
        synchronized(lock) {
            val owner = appOwners[pkg]
            if (owner == null || owner == sessionId) {
                appOwners[pkg] = sessionId
                sessionApps.getOrPut(sessionId) { LinkedHashSet() } += pkg
                return AcquireResult.Acquired
            }
            detectCycleLocked(sessionId, pkg)?.let { cycle ->
                return AcquireResult.DeadlockDetected(cycle)
            }
            initialOwner = owner
            waitEdges[sessionId] = pkg
            signal = CompletableDeferred()
            waiters.getOrPut(pkg) { mutableListOf() } += signal
        }

        val outcome = try {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                while (true) {
                    signal.await()
                    val retryOrResult = synchronized(lock) {
                        val owner = appOwners[pkg]
                        if (owner == null || owner == sessionId) {
                            appOwners[pkg] = sessionId
                            sessionApps.getOrPut(sessionId) { LinkedHashSet() } += pkg
                            return@synchronized AcquireResult.Acquired
                        }
                        detectCycleLocked(sessionId, pkg)?.let { cycle ->
                            return@synchronized AcquireResult.DeadlockDetected(cycle)
                        }
                        // 被唤醒但已被其他竞争协程抢先获取：重新登记新信号继续等待剩余超时。
                        waitEdges[sessionId] = pkg
                        signal = CompletableDeferred()
                        waiters.getOrPut(pkg) { mutableListOf() } += signal
                        null
                    }
                    if (retryOrResult != null) return@withTimeoutOrNull retryOrResult
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
        } finally {
            synchronized(lock) {
                if (waitEdges[sessionId] == pkg) waitEdges.remove(sessionId)
                waiters[pkg]?.remove(signal)
                if (waiters[pkg]?.isEmpty() == true) waiters.remove(pkg)
            }
        }
        return outcome ?: AcquireResult.TimedOut(synchronized(lock) { appOwners[pkg] ?: initialOwner })
    }

    fun releasePackage(sessionId: String, packageName: String) {
        val pkg = packageName.trim()
        val toWake = synchronized(lock) {
            if (appOwners[pkg] != sessionId) return
            appOwners.remove(pkg)
            sessionApps[sessionId]?.remove(pkg)
            if (sessionApps[sessionId]?.isEmpty() == true) sessionApps.remove(sessionId)
            waiters.remove(pkg).orEmpty()
        }
        toWake.forEach { it.complete(Unit) }
    }

    fun releaseSession(sessionId: String) {
        val toWake = synchronized(lock) {
            waitEdges.remove(sessionId)
            val owned = sessionApps.remove(sessionId) ?: return
            owned.flatMap { pkg ->
                if (appOwners[pkg] == sessionId) {
                    appOwners.remove(pkg)
                    waiters.remove(pkg).orEmpty()
                } else {
                    emptyList()
                }
            }
        }
        toWake.forEach { it.complete(Unit) }
    }

    private fun detectCycleLocked(startSession: String, targetPackage: String): List<String>? {
        val path = mutableListOf(startSession)
        var currentPkg: String? = targetPackage
        val visited = HashSet<String>().apply { add(startSession) }
        while (currentPkg != null) {
            val owner = appOwners[currentPkg] ?: return null
            if (owner == startSession) {
                path += owner
                return path
            }
            if (!visited.add(owner)) return null
            path += owner
            currentPkg = waitEdges[owner]
        }
        return null
    }
}
