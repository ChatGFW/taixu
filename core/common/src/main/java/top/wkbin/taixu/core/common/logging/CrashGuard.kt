package top.wkbin.taixu.core.common.logging

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.time.Instant

/** 崩溃/异常退出类别；[countsAsLoop] 控制是否计入短时间连续崩溃检测。 */
enum class CrashExitKind(val id: String, val countsAsLoop: Boolean) {
    CRASH("crash", true),
    ANR("anr", true),
    NATIVE("native", true),
    /** 系统低内存回收并非应用自身缺陷，仅落盘留痕，不触发安全模式。 */
    LOW_MEMORY("lowmemory", false),
}

/** 落盘的单个退出记录元数据。 */
data class CrashLoopEntry(
    val atMs: Long,
    val kind: CrashExitKind,
    val process: String,
    val headline: String,
    val file: File,
)

/** 从系统 [ApplicationExitInfo] 映射出的待导入退出事件。 */
data class SystemProcessExit(
    val atMs: Long,
    val kind: CrashExitKind,
    val process: String,
    val description: String,
    val details: String,
    val trace: () -> String? = { null },
)

/**
 * 崩溃循环记录存储：每次退出保存为 `<atMs>-<kind>.txt`，最多保留 [MAX_FILES] 条。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * 来源包括：未捕获异常（当场写入）与系统退出原因（Android 11+ 启动时增量补记，
 * 按 `exits-seen` 高水位去重）。当 [LOOP_WINDOW_MS] 内计入循环的退出数 >= [LOOP_THRESHOLD] 时，
 * [inCrashLoop] 返回 `true`。
 */
class CrashLoopStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Synchronized
    fun record(
        kind: CrashExitKind,
        atMs: Long,
        process: String,
        headline: String,
        body: String,
    ): File? = runCatching {
        dir.mkdirs()
        var file = File(dir, "$atMs-${kind.id}.txt")
        if (file.exists()) {
            file = File(dir, "$atMs-${kind.id}-${System.nanoTime() % 10000}.txt")
        }
        val safeHeadline = headline.lineSequence().firstOrNull().orEmpty().take(MAX_HEADLINE)
        file.writeText(
            "kind: ${kind.id}\nprocess: $process\nat: ${Instant.ofEpochMilli(atMs)}\nheadline: $safeHeadline\n\n$body",
        )
        prune()
        file
    }.getOrNull()

    /** 记录未捕获异常：标题取异常链首尾摘要，正文保留完整堆栈。 */
    fun recordUncaught(thread: Thread, error: Throwable, process: String): File? =
        record(
            kind = CrashExitKind.CRASH,
            atMs = clock(),
            process = process,
            headline = headline(error),
            body = "thread: ${thread.name}\n\n${error.stackTraceToString()}",
        )

    /** 按时间倒序返回已落盘记录。 */
    fun list(): List<CrashLoopEntry> = files().mapNotNull(::parse).sortedByDescending { it.atMs }

    /** 最近 [LOOP_WINDOW_MS] 内计入崩溃循环的退出次数是否达到 [LOOP_THRESHOLD]。 */
    fun inCrashLoop(): Boolean {
        val now = clock()
        return list().count { it.kind.countsAsLoop && (now - it.atMs) in 0..LOOP_WINDOW_MS } >= LOOP_THRESHOLD
    }

    /** 增量导入系统退出记录：仅处理 `atMs > seen`，完成后推进 `exits-seen`。返回新增条数。 */
    @Synchronized
    fun importExits(exits: List<SystemProcessExit>): Int {
        if (exits.isEmpty()) return 0
        val mark = File(dir, SEEN_FILE)
        val seen = runCatching { mark.readText().trim().toLong() }.getOrDefault(0L)
        val fresh = exits.filter { it.atMs > seen }.sortedBy { it.atMs }
        fresh.forEach { exit ->
            val traceText = runCatching { exit.trace() }.getOrNull()
            val body = exit.details + (traceText?.let { "\n\n$it" }.orEmpty())
            record(
                kind = exit.kind,
                atMs = exit.atMs,
                process = exit.process,
                headline = exit.description.ifBlank { exit.kind.id },
                body = body,
            )
        }
        runCatching {
            dir.mkdirs()
            mark.writeText(maxOf(seen, exits.maxOf { it.atMs }).toString())
        }
        return fresh.size
    }

    private fun files(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().toList()

    private fun prune() {
        files()
            .sortedByDescending { it.name.substringBefore('-').toLongOrNull() ?: 0L }
            .drop(MAX_FILES)
            .forEach { runCatching { it.delete() } }
    }

    private fun parse(file: File): CrashLoopEntry? = runCatching {
        val atMs = file.name.substringBefore('-').toLong()
        val kindId = file.name.removeSuffix(".txt").split('-').getOrNull(1)
        val kind = CrashExitKind.entries.firstOrNull { it.id == kindId } ?: return null
        val head = file.bufferedReader().useLines { lines -> lines.take(5).toList() }
        fun field(name: String) = head.firstOrNull { it.startsWith("$name: ") }?.substringAfter(": ").orEmpty()
        CrashLoopEntry(atMs, kind, field("process"), field("headline"), file)
    }.getOrNull()

    companion object {
        const val MAX_FILES: Int = 20
        const val LOOP_WINDOW_MS: Long = 10 * 60_000L
        const val LOOP_THRESHOLD: Int = 3
        private const val MAX_HEADLINE: Int = 300
        private const val SEEN_FILE: String = "exits-seen"

        fun headline(error: Throwable): String {
            val root = generateSequence(error) { it.cause.takeIf { c -> c !== it } }.take(20).last()
            fun formatOne(t: Throwable): String =
                t.javaClass.name + (t.message?.lineSequence()?.firstOrNull()?.let { ": $it" }.orEmpty())
            return formatOne(error) + if (root !== error) " (caused by ${formatOne(root)})" else ""
        }
    }
}

/**
 * 进程级崩溃循环哨兵：配合 [CrashReporter] 记录未捕获异常，并在 Android 11+ 启动时
 * 补录系统 [ApplicationExitInfo]（ANR / native 崩溃 / 低内存被杀），据此决定是否进入安全模式。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object CrashGuard {
    private const val TRACE_MAX_BYTES = 64 * 1024
    private const val EXITS_MAX = 16

    @Volatile
    private var cachedStore: CrashLoopStore? = null

    /** 本次启动是否检测到连续崩溃（安全模式）。 */
    @Volatile
    var isCrashLoop: Boolean = false
        private set

    fun dir(context: Context): File = File(context.filesDir, "logs/crash/guard")

    fun store(context: Context): CrashLoopStore =
        cachedStore ?: synchronized(this) {
            cachedStore ?: CrashLoopStore(dir(context)).also { cachedStore = it }
        }

    /** 将已脱敏的未捕获异常报告写入崩溃循环账本（绝不写入原始凭证）。 */
    fun recordRedactedUncaught(context: Context, redactedHeadline: String, redactedReport: String) {
        val process = currentProcessName(context)
        runCatching {
            store(context).record(
                kind = CrashExitKind.CRASH,
                atMs = System.currentTimeMillis(),
                process = process,
                headline = redactedHeadline,
                body = redactedReport,
            )
        }
    }

    /** 将未捕获异常写入崩溃循环账本。 */
    fun recordUncaught(context: Context, thread: Thread, error: Throwable) {
        val process = currentProcessName(context)
        runCatching { store(context).recordUncaught(thread, error, process) }
    }

    /**
     * 启动时检查：Android 11+ 增量补录系统退出原因，然后计算并缓存 [isCrashLoop]。
     * 返回 `true` 表示应进入安全模式，跳过自动拉起的后台任务与中断恢复。
     */
    fun inspectOnStartup(context: Context): Boolean {
        val loopStore = store(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { loopStore.importExits(readSystemExits(context)) }
        }
        return loopStore.inCrashLoop().also { isCrashLoop = it }
    }

    private fun currentProcessName(context: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }.getOrNull() ?: context.packageName
        } else {
            context.packageName
        }

    @TargetApi(Build.VERSION_CODES.R)
    private fun readSystemExits(context: Context): List<SystemProcessExit> {
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        return am.getHistoricalProcessExitReasons(context.packageName, 0, EXITS_MAX).mapNotNull { info ->
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_ANR -> CrashExitKind.ANR
                ApplicationExitInfo.REASON_CRASH_NATIVE -> CrashExitKind.NATIVE
                ApplicationExitInfo.REASON_LOW_MEMORY -> CrashExitKind.LOW_MEMORY
                else -> return@mapNotNull null
            }
            SystemProcessExit(
                atMs = info.timestamp,
                kind = kind,
                process = info.processName ?: context.packageName,
                description = info.description.orEmpty(),
                details = "importance: ${info.importance}\npss: ${info.pss} KB\nrss: ${info.rss} KB\nstatus: ${info.status}",
                trace = { if (kind == CrashExitKind.ANR) readTrace(info) else null },
            )
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun readTrace(info: ApplicationExitInfo): String? = info.traceInputStream?.use { input ->
        val buf = ByteArray(TRACE_MAX_BYTES)
        var total = 0
        while (total < TRACE_MAX_BYTES) {
            val read = input.read(buf, total, TRACE_MAX_BYTES - total)
            if (read < 0) break
            total += read
        }
        String(buf, 0, total, Charsets.UTF_8)
    }
}
