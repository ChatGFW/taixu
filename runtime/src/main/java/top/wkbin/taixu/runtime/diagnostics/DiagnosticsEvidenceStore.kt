package top.wkbin.taixu.runtime.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 脱敏无内容（content-free）诊断环形缓冲区（净室移植自 dsh-Go `EvidenceStore`）。
 *
 * - 读写均受 [MAX_ENTRIES] 与 [MAX_FILE_BYTES] 硬上限约束，防止日志膨胀；
 * - [sanitize] 仅保留白名单来源、异常类名、运行阶段/后端标识与包名行号坐标，丢弃任何用户输入/堆栈详情文本；
 * - 旧文件损坏时在下次 [append] 时自愈覆盖，并以 `fsync` + 原子替换落盘。
 */
enum class EvidenceKind(val fileName: String) {
    APP_ERRORS("appErrors.json"),
    RUNTIME_STAGES("runtimeStages.json"),
}

class DiagnosticsEvidenceStore(private val directory: File) {
    private val json = Json { ignoreUnknownKeys = false }

    @Synchronized
    fun read(kind: EvidenceKind): List<JsonObject> {
        val file = targetFile(kind)
        if (!file.exists()) return emptyList()
        val bytes = RandomAccessFile(file, "r").use { input ->
            val size = input.length()
            check(size <= MAX_FILE_BYTES) { "evidence_oversized" }
            ByteArray(size.toInt()).also { input.readFully(it) }
        }
        val array = json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonArray
        val start = maxOf(0, array.size - MAX_ENTRIES)
        return (start until array.size).mapNotNull { idx ->
            val row = array[idx] as? JsonObject ?: return@mapNotNull null
            val fields = row.entries.associate { (k, v) -> k to unwrapPrimitive(v) }
            val at = (row["at"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return@mapNotNull null
            sanitize(kind, fields, at)
        }
    }

    @Synchronized
    fun append(
        kind: EvidenceKind,
        fields: Map<String, Any?>,
        at: Long = System.currentTimeMillis(),
    ) {
        val record = requireNotNull(sanitize(kind, fields, at)) { "invalid_evidence" }
        val existing = runCatching { read(kind) }.getOrDefault(emptyList())
        val records = (existing.takeLast(MAX_ENTRIES - 1) + record).toMutableList()
        var encoded = encodeArray(records)
        while (encoded.size > MAX_FILE_BYTES && records.size > 1) {
            records.removeAt(0)
            encoded = encodeArray(records)
        }
        check(encoded.size <= MAX_FILE_BYTES) { "evidence_oversized" }
        check(directory.isDirectory || directory.mkdirs()) { "unable to create evidence directory" }

        val target = targetFile(kind)
        val tmp = File(directory, "${kind.fileName}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(encoded)
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun targetFile(kind: EvidenceKind): File = File(directory, kind.fileName)

    private fun encodeArray(items: List<JsonObject>): ByteArray =
        json.encodeToString(JsonArray.serializer(), JsonArray(items)).toByteArray(Charsets.UTF_8)

    private fun unwrapPrimitive(element: Any?): Any? {
        val prim = element as? JsonPrimitive ?: return null
        return if (prim.isString) prim.contentOrNull else prim.intOrNull ?: prim.longOrNull
    }

    companion object {
        const val MAX_ENTRIES = 40
        const val MAX_FILE_BYTES = 24 * 1024

        val ERROR_SOURCES = setOf("ui", "runtime", "harness", "bridge")
        val ERROR_TYPES = setOf(
            "IllegalStateException",
            "IllegalArgumentException",
            "IndexOutOfBoundsException",
            "SecurityException",
            "TimeoutException",
            "IOException",
            "SocketException",
            "SerializationException",
            "OtherError",
        )
        val STAGES = setOf(
            "preparing",
            "extracting",
            "starting",
            "running",
            "stopping",
            "completed",
            "cancelled",
            "failed",
            "recovering",
        )
        val BACKENDS = setOf("proot", "shizuku", "root", "ssh", "local", "unknown")

        private val STACK_LOCATION = Regex(
            """^\s*(?:at\s+)?((?:top\.wkbin\.taixu|java|kotlin)\.[A-Za-z0-9_.$]{1,120}\([A-Za-z0-9_.-]{1,80}:[0-9]{1,7}\))\s*$""",
        )

        fun sanitize(
            kind: EvidenceKind,
            fields: Map<String, Any?>,
            at: Long,
        ): JsonObject? {
            if (at < 0L) return null
            return when (kind) {
                EvidenceKind.APP_ERRORS -> {
                    val source = (fields["source"] as? String)?.takeIf { it in ERROR_SOURCES } ?: return null
                    val errorType = (fields["errorType"] as? String)
                        ?.takeIf { it in ERROR_TYPES }
                        ?: "OtherError"
                    val rawStack = (fields["stack"] as? String)?.take(2048).orEmpty()
                    val safeStack = rawStack.lineSequence()
                        .mapNotNull { line -> STACK_LOCATION.matchEntire(line)?.groupValues?.get(1) }
                        .filter { it.length <= 160 }
                        .take(6)
                        .joinToString("\n")
                    buildJsonObject {
                        put("at", at)
                        put("source", source)
                        put("errorType", errorType)
                        put("stack", safeStack)
                    }
                }

                EvidenceKind.RUNTIME_STAGES -> {
                    val stage = (fields["stage"] as? String)?.takeIf { it in STAGES } ?: return null
                    val backend = (fields["backend"] ?: "unknown") as? String ?: return null
                    if (backend !in BACKENDS) return null
                    val code = (fields["code"] as? Number)?.toInt()
                    buildJsonObject {
                        put("at", at)
                        put("stage", stage)
                        put("backend", backend)
                        if (code != null) put("code", code)
                    }
                }
            }
        }
    }
}
