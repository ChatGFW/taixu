package top.wkbin.taixu.runtime.shell

import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.common.logging.StreamingSecretLineRedactor
import top.wkbin.taixu.core.model.StorageMountBinding
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.RuntimeSafeModeTracker
import top.wkbin.taixu.runtime.bridge.SandboxCredentialStore
import top.wkbin.taixu.runtime.backend.BackendSelector
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ProcessType {
    TERMINAL,
    SERVICE,
    COMMAND,
    UNKNOWN,
}

data class ManagedProcess(
    val id: String,
    val startedAt: Long,
    val session: LinuxSession,
    val toolId: String? = null,
    val pid: Long? = session.pid,
    val type: ProcessType = ProcessType.UNKNOWN,
    val distroId: String? = null,
)

interface ProcessRegistry {
    suspend fun start(
        id: String,
        command: ShellCommand,
        toolId: String? = null,
        type: ProcessType = ProcessType.SERVICE,
        distroId: String? = null,
        mounts: List<StorageMountBinding> = emptyList(),
    ): ManagedProcess
    suspend fun stop(id: String): Boolean
    suspend fun stopInstance(process: ManagedProcess): Boolean = false
    suspend fun stopAll()
    suspend fun cleanupDeadProcesses(): Int

    /** 回收 [port] 上被遗弃的本运行时监听者（上一代 tracer 消失后留下的孤儿），返回收到信号的进程数。 */
    suspend fun reclaimListeningPort(port: Int, protectedSessions: Set<Long> = emptySet()): Int
    fun list(): List<ManagedProcess>
    fun observeLogs(idOrToolId: String): Flow<List<String>>
    fun getLogs(idOrToolId: String): List<String>
    fun clearLogs(idOrToolId: String)
}

internal fun interface RegistrySessionFactory {
    suspend fun open(command: ShellCommand, distroId: String?, mounts: List<StorageMountBinding>): LinuxSession
}

class ProcessCleanupException(val failures: List<Throwable>) :
    // 带上第一个失败的原因：UI 只展示这条 message，不带上就只能看到「1 项进程资源清理失败」。
    IllegalStateException(
        "${failures.size} 项进程资源清理失败：${failures.firstOrNull()?.message}",
        failures.firstOrNull(),
    ) {
    init { failures.drop(1).forEach(::addSuppressed) }
}

class ProcessRegistryImpl internal constructor(
    private val sessionFactory: RegistrySessionFactory,
    private val scope: CoroutineScope,
    private val reclaimer: SandboxPortReclaimer? = null,
    private val safeModeTracker: RuntimeSafeModeTracker? = null,
    private val redactor: SensitiveDataRedactor? = null,
) : ProcessRegistry {
    constructor(
        pathManager: RuntimePathManager,
        backendSelector: BackendSelector,
        sandboxCredentials: SandboxCredentialStore? = null,
        safeModeTracker: RuntimeSafeModeTracker? = null,
        redactor: SensitiveDataRedactor? = null,
    ) : this(
        RegistrySessionFactory { command, distroId, mounts ->
            val safeDistro = distroId?.lowercase()?.trim()?.takeIf { it.isNotBlank() }
                ?: pathManager.listInstalledDistroIds().firstOrNull() ?: "ubuntu"
            ProcessLinuxSession(
                backendSelector.active().build(
                    prootBinary = pathManager.activeProotFile(),
                    rootfsDir = pathManager.rootfsDir(safeDistro),
                    workspaceDir = pathManager.workspaceDir,
                    homeDir = pathManager.homeDir(safeDistro),
                    optDir = pathManager.taixuRootDir(safeDistro),
                    tmpDir = pathManager.tmpDir,
                    // 空 sessionId 落到 shared。全局根含 sessions/，不能当挂载源。
                    attachmentsDir = pathManager.sessionAttachmentsDir(command.sessionId),
                    sharedSkillsDir = pathManager.attachmentsSkillsDir,
                    command = command,
                    mounts = mounts,
                    hostCredential = sandboxCredentials?.environment(safeDistro).orEmpty(),
                ),
                hostEnvironment = pathManager.hostProcessEnvironment(safeDistro),
            )
        },
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        // 客态进程的可执行文件要么在各发行版 rootfs/opt/home 之下，要么就是我们自己的 PRoot
        // tracer（随 APK 解出的 native 库目录）。两者都算本运行时的进程，才可能被回收。
        SandboxPortReclaimer(listOfNotNull(pathManager.baseDir, pathManager.bundledProotFile.parentFile)),
        safeModeTracker,
        redactor,
    )

    private class Entry(val id: String) {
        @Volatile var session: LinuxSession? = null
        @Volatile var process: ManagedProcess? = null
        var reader: Job? = null
        var sessionClosed = false
        @Volatile var stoppedByUser = false
    }
    private val mutex = Mutex()
    private val processes = ConcurrentHashMap<String, Entry>()
    private val logs = ProcessLogStore()

    init {
        scope.launch {
            while (true) {
                delay(60_000)
                logs.prune()
            }
        }
    }

    override suspend fun start(
        id: String,
        command: ShellCommand,
        toolId: String?,
        type: ProcessType,
        distroId: String?,
        mounts: List<StorageMountBinding>,
    ): ManagedProcess = mutex.withLock {
        processes[id]?.let { release(it) }
        currentCoroutineContext().ensureActive()
        scope.coroutineContext.ensureActive()
        val entry = Entry(id)
        processes[id] = entry
        try {
            entry.session = sessionFactory.open(command, distroId, mounts)
            val session = checkNotNull(entry.session)
            entry.process = ManagedProcess(id, System.currentTimeMillis(), session, toolId, type = type, distroId = distroId)
            currentCoroutineContext().ensureActive()
            entry.reader = readLogs(entry, session, setOf(toolId ?: id, id))
            currentCoroutineContext().ensureActive()
            checkNotNull(entry.process)
        } catch (failure: Throwable) {
            try { release(entry) } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun readLogs(entry: Entry, session: LinuxSession, logKeys: Set<String>): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            logKeys.forEach { key ->
                logs.retain(key)
                logs.append(key, "[TaiXu] 正在启动服务进程...")
            }
            var streamFailed = false
            val lineRedactor = StreamingSecretLineRedactor(redactor)
            try {
                session.output.collect { terminalOutput ->
                    terminalOutput.text.lineSequence()
                        .filter { it.isNotBlank() }
                        .forEach { rawLine ->
                            val line = lineRedactor.redactLine(rawLine)
                            logKeys.forEach { logs.append(it, line) }
                        }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                streamFailed = true
            } finally {
                val exitNotice = "[TaiXu] 服务进程已停止"
                if (!entry.stoppedByUser && safeModeTracker != null) {
                    val primaryKey = logKeys.first()
                    val tail = logs.get(primaryKey).takeLast(40).joinToString("\n")
                    val startedAt = entry.process?.startedAt
                    val upMs = startedAt?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) }
                    val exitCode = if (streamFailed) 1 else 137
                    val report = safeModeTracker.onProcessExited(exitCode = exitCode, outputTail = tail, upMs = upMs)
                    val summaryLine = "[TaiXu] 故障归因: kind=${report.kind.wire}" +
                        (report.summary?.let { " | $it" } ?: "")
                    logKeys.forEach { logs.append(it, summaryLine) }
                }
                logKeys.forEach { key ->
                    logs.append(key, exitNotice)
                    logs.release(key)
                }
            }
        }

    override suspend fun stop(id: String): Boolean {
        val target = processes[id]
        return mutex.withLock {
            if (target == null || processes[id] !== target) return@withLock false
            release(target)
            true
        }
    }

    override suspend fun stopInstance(process: ManagedProcess): Boolean = mutex.withLock {
        val target = processes[process.id]
        if (target?.process !== process) return@withLock !process.session.isAlive
        release(target)
        true
    }

    override suspend fun stopAll() = mutex.withLock {
        releaseAll(processes.values.toList())
    }

    override suspend fun cleanupDeadProcesses(): Int = mutex.withLock {
        val dead = processes.values.filter { it.session?.isAlive != true }
        releaseAll(dead)
        dead.size
    }

    /**
     * 只回收与 [port] 相关或（网络表不可读时）已被遗弃的本运行时进程。
     * 登记表进程与 [protectedSessions]（终端会话、前台命令）全部列为保护名单。
     */
    override suspend fun reclaimListeningPort(port: Int, protectedSessions: Set<Long>): Int = mutex.withLock {
        val reclaimer = this.reclaimer ?: return@withLock 0
        val registered = processes.values.filter { it.session?.isAlive == true }.mapNotNull { it.process?.pid }.toSet()
        withContext(Dispatchers.IO) { reclaimer.reclaim(port, registered + protectedSessions) }
    }

    private suspend fun releaseAll(entries: List<Entry>) = withContext(NonCancellable) {
        val failures = mutableListOf<Throwable>()
        entries.forEach { entry ->
            try { release(entry) } catch (failure: Throwable) { failures += failure }
        }
        if (failures.isNotEmpty()) throw ProcessCleanupException(failures)
    }

    private suspend fun release(entry: Entry) = withContext(NonCancellable) {
        entry.stoppedByUser = true
        val failures = mutableListOf<Throwable>()
        try { entry.reader?.cancelAndJoin() } catch (failure: Throwable) { failures += failure }
        if (!entry.sessionClosed) {
            try {
                entry.session?.close()
                entry.sessionClosed = true
            } catch (failure: Throwable) { failures += failure }
        }
        if (failures.isNotEmpty()) throw ProcessCleanupException(failures)
        processes.remove(entry.id, entry)
        Unit
    }

    override fun list(): List<ManagedProcess> = processes.values.mapNotNull { it.process }.sortedBy { it.startedAt }

    override fun observeLogs(idOrToolId: String): Flow<List<String>> =
        logs.observe(idOrToolId)

    override fun getLogs(idOrToolId: String): List<String> =
        logs.get(idOrToolId)

    override fun clearLogs(idOrToolId: String) {
        logs.clear(idOrToolId)
    }
}
