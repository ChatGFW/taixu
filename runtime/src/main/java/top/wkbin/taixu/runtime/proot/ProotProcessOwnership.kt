package top.wkbin.taixu.runtime.proot

import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/**
 * `/proc/<pid>` 快照记录（仅包含同 UID 或仍需跟踪的进程）。
 * 不向日志输出完整环境变量。
 */
data class ProotProcessRecord(
    val pid: Int,
    val parentPid: Int,
    val startTimeTicks: String,
    val argv: List<String>,
    val markerRoot: String?,
    val cwd: String?,
) {
    val isProot: Boolean
        get() = argv.firstOrNull()?.substringAfterLast('/') in setOf("libproot.so", "proot")
}

/**
 * `/proc` 读取抽象：区分"进程已确认不存在"与"读取失败（uncertain）"。
 */
interface ProotProcessReader {
    fun pids(): List<Int>

    /** 仅在 `/proc/<pid>` 明确不存在时返回 null；权限/IO 等其它失败直接抛异常。 */
    fun uid(pid: Int): Int?
    fun stat(pid: Int): String
    fun cmdline(pid: Int): String
    fun environ(pid: Int): String
    fun cwd(pid: Int): String
}

object ProcFsProcessReader : ProotProcessReader {
    override fun pids(): List<Int> {
        val root = File("/proc")
        val entries = root.listFiles() ?: error("Unable to enumerate /proc")
        return entries.mapNotNull { it.name.toIntOrNull() }
    }

    override fun uid(pid: Int): Int? {
        val dir = File("/proc/$pid")
        if (!dir.exists()) return null
        val status = File(dir, "status")
        val lines = try {
            status.readLines()
        } catch (_: FileNotFoundException) {
            return if (!dir.exists()) null else error("Missing status for live pid=$pid")
        }
        val uidLine = lines.firstOrNull { it.startsWith("Uid:") } ?: error("Uid line missing for pid=$pid")
        return uidLine.removePrefix("Uid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
            ?: error("Malformed Uid line for pid=$pid")
    }

    override fun stat(pid: Int): String = File("/proc/$pid/stat").readText()

    override fun cmdline(pid: Int): String = File("/proc/$pid/cmdline").readText()

    override fun environ(pid: Int): String = File("/proc/$pid/environ").readText()

    override fun cwd(pid: Int): String {
        val target = File("/proc/$pid/cwd").toPath()
        return try {
            Files.readSymbolicLink(target).toString()
        } catch (e: NoSuchFileException) {
            throw e
        }
    }
}

data class ProotProcessSnapshot(
    val records: List<ProotProcessRecord>,
    val uncertain: Set<Int>,
    val retired: Set<Int>,
    val enumerationFailed: Boolean,
) {
    val fullyObserved: Boolean
        get() = !enumerationFailed && uncertain.isEmpty()
}

internal class RootfsCleanupTracker {
    val known = mutableMapOf<Int, String>()
}

/**
 * 基于 rootfs 根目录边界的 PRoot 进程归属识别（净室移植自 dsh-Go `RuntimeProcessOwnership`）。
 *
 * 与宽泛字符串匹配（如只看 `/opt/...`）不同，显式将所有权收敛到指定 `rootfs` 路径：
 * - 通过 `TAIXU_RUNTIME_ROOT` 环境变量标记、`cwd`、`argv`（含 `-r` / `--rootfs=` / bind 冒号段）识别直接子进程；
 * - 即使读取 `/proc/<pid>/environ` 等字段受限（非 root 读取或竞争退出），仍保留 `uncertain` 避免误判；
 * - 对确认归属的父进程沿 `parentPid` 做传递闭包，捕获孤儿/脱离终端的子孙进程。
 */
object ProotProcessOwnership {
    const val ENV_MARKER = "TAIXU_RUNTIME_ROOT"

    private data class CleanupScope(val root: String, val uid: Int)

    private val cleanupTrackers = mutableMapOf<CleanupScope, RootfsCleanupTracker>()

    @Synchronized
    internal fun cleanupTracker(canonicalRoot: String, uid: Int): RootfsCleanupTracker =
        cleanupTrackers.getOrPut(CleanupScope(canonicalRoot, uid)) { RootfsCleanupTracker() }

    fun within(path: String?, root: String): Boolean =
        path == root || path?.startsWith("$root/") == true

    fun scan(
        reader: ProotProcessReader,
        uid: Int,
        appPid: Int,
        knownPids: Set<Int> = emptySet(),
    ): ProotProcessSnapshot {
        val enumeration = runCatching { reader.pids() }
        val records = mutableListOf<ProotProcessRecord>()
        val uncertain = mutableSetOf<Int>()
        val retired = mutableSetOf<Int>()

        val candidates = (enumeration.getOrDefault(emptyList()) + knownPids).toSet()
        for (pid in candidates) {
            if (pid == appPid) continue
            val ownerResult = runCatching { reader.uid(pid) }
            if (ownerResult.isFailure) {
                uncertain += pid
                continue
            }
            if (ownerResult.getOrNull() != uid) {
                retired += pid
                continue
            }

            val statResult = runCatching { reader.stat(pid) }
            if (statResult.isFailure) {
                val recheckOwner = runCatching { reader.uid(pid) }
                if (recheckOwner.isSuccess && recheckOwner.getOrNull() != uid) {
                    retired += pid
                } else {
                    uncertain += pid
                }
                continue
            }

            val statText = statResult.getOrThrow()
            val stateChar = statText.substringAfterLast(") ", "").firstOrNull()
            if (stateChar == 'Z' || stateChar == 'X') {
                retired += pid
                continue
            }
            val identity = parseStat(statText)
            if (identity == null) {
                uncertain += pid
                continue
            }

            fun readField(block: () -> String): String? = try {
                block()
            } catch (_: Exception) {
                uncertain += pid
                null
            }

            val argv = readField { reader.cmdline(pid) }
                ?.split('\u0000')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            val marker = readField { reader.environ(pid) }
                ?.split('\u0000')
                ?.firstOrNull { it.startsWith("$ENV_MARKER=") }
                ?.substringAfter('=')
            val cwd = readField { reader.cwd(pid) }

            records += ProotProcessRecord(
                pid = pid,
                parentPid = identity.first,
                startTimeTicks = identity.second,
                argv = argv,
                markerRoot = marker,
                cwd = cwd,
            )
        }
        return ProotProcessSnapshot(
            records = records,
            uncertain = uncertain,
            retired = retired,
            enumerationFailed = enumeration.isFailure,
        )
    }

    fun owned(
        records: List<ProotProcessRecord>,
        roots: Set<String>,
        appPid: Int,
        known: Map<Int, String> = emptyMap(),
    ): List<ProotProcessRecord> {
        val ownedPids = records.filter { record ->
            record.pid != appPid && (
                known[record.pid] == record.startTimeTicks ||
                    roots.any { root ->
                        record.markerRoot == root ||
                            within(record.cwd, root) ||
                            record.argv.any { arg ->
                                within(arg, root) ||
                                    arg == "--rootfs=$root" ||
                                    arg.startsWith("$root:") ||
                                    arg.split(':').any { within(it, root) }
                            }
                    }
                )
        }.mapTo(mutableSetOf()) { it.pid }

        var changed: Boolean
        do {
            changed = false
            for (record in records) {
                if (record.pid != appPid && record.parentPid in ownedPids && ownedPids.add(record.pid)) {
                    changed = true
                }
            }
        } while (changed)

        return records.filter { it.pid in ownedPids }
    }

    /**
     * 解析 `/proc/<pid>/stat`：进程名 `(comm)` 允许含空格和括号，必须从最后一个 `") "` 后切分。
     * 返回 `(ppid, starttime)`。
     */
    fun parseStat(text: String): Pair<Int, String>? {
        val tail = text.substringAfterLast(") ", "").trim().split(Regex(" +"))
        if (tail.size < 20) return null
        val ppid = tail[1].toIntOrNull() ?: return null
        return ppid to tail[19]
    }
}
