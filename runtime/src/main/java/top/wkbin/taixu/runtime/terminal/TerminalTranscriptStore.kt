package top.wkbin.taixu.runtime.terminal

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import top.wkbin.taixu.runtime.RuntimePathManager

@Serializable
data class TerminalTranscriptSnapshot(
    val sessionId: String,
    val label: String,
    val distroId: String,
    val workingDirectory: String,
    val savedAtMs: Long,
    val tailText: String,
)

/**
 * 原生 PTY 终端滚动缓冲快照存储：
 * - App 退后台或切换/关闭会话前抽取终端屏幕尾部文本并剥离 ANSI 控制序列；
 * - 原子写入 `logs/terminal-snapshots/<id>.json`（保留最多 10 条），
 *   下次进入终端时可随时回顾上次中断前输出并一键在原工作目录重建终端现场。
 */
class TerminalTranscriptStore(
    private val rootDir: File,
) {
    constructor(pathManager: RuntimePathManager) : this(File(pathManager.logsDir, "terminal-snapshots"))

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Synchronized
    fun save(
        sessionId: String,
        label: String,
        distroId: String,
        workingDirectory: String,
        rawTranscript: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TerminalTranscriptSnapshot? {
        val safeId = sessionId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (safeId.isBlank()) return null
        val cleaned = sanitizeTranscript(rawTranscript)
        if (cleaned.isBlank()) return null

        val snapshot = TerminalTranscriptSnapshot(
            sessionId = safeId,
            label = label.ifBlank { "终端会话" },
            distroId = distroId.ifBlank { "ubuntu" },
            workingDirectory = workingDirectory.ifBlank { "/workspace" },
            savedAtMs = nowMs,
            tailText = cleaned,
        )
        rootDir.mkdirs()
        val target = File(rootDir, "$safeId.json")
        val tmp = File(rootDir, "$safeId.json.tmp")
        val encoded = json.encodeToString(TerminalTranscriptSnapshot.serializer(), snapshot) + "\n"
        FileOutputStream(tmp).use { out ->
            out.write(encoded.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        pruneExcessLocked()
        return snapshot
    }

    @Synchronized
    fun listRecent(): List<TerminalTranscriptSnapshot> {
        if (!rootDir.isDirectory) return emptyList()
        return rootDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.mapNotNull { file ->
                runCatching {
                    json.decodeFromString(TerminalTranscriptSnapshot.serializer(), file.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            ?.sortedByDescending { it.savedAtMs }
            .orEmpty()
    }

    @Synchronized
    fun delete(sessionId: String): Boolean {
        val safeId = sessionId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (safeId.isBlank()) return false
        return File(rootDir, "$safeId.json").delete()
    }

    @Synchronized
    fun clearAll() {
        if (!rootDir.isDirectory) return
        rootDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { it.delete() }
    }

    private fun pruneExcessLocked() {
        val existing = listRecent()
        if (existing.size <= MAX_SNAPSHOTS) return
        existing.drop(MAX_SNAPSHOTS).forEach { stale ->
            File(rootDir, "${stale.sessionId}.json").delete()
        }
    }

    companion object {
        const val MAX_SNAPSHOTS = 10
        const val MAX_TAIL_LINES = 80
        const val MAX_TAIL_BYTES = 12 * 1024
        private val ANSI_ESCAPE_RE = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")

        internal fun sanitizeTranscript(raw: String): String {
            val noAnsi = ANSI_ESCAPE_RE.replace(raw, "").replace("\r", "")
            val lines = noAnsi.lineSequence()
                .map { it.trimEnd() }
                .dropWhile { it.isBlank() }
                .toMutableList()
            while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
            if (lines.isEmpty()) return ""
            val sliced = if (lines.size > MAX_TAIL_LINES) lines.takeLast(MAX_TAIL_LINES) else lines
            var joined = sliced.joinToString("\n")
            if (joined.toByteArray(Charsets.UTF_8).size > MAX_TAIL_BYTES) {
                joined = joined.takeLast(MAX_TAIL_BYTES / 2)
            }
            return joined
        }
    }
}
