package top.wkbin.taixu.runtime.rootfs

import java.io.File
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class SnapshotCompression(val extension: String, val wireName: String) {
    ZSTD("tar.zst", "zstd"),
    GZIP("tar.gz", "gzip"),
    XZ("tar.xz", "xz"),
    AUTO("tar.gz", "auto"),
}

@Serializable
data class RootfsSnapshotManifest(
    val formatVersion: Int = 1,
    val distroId: String,
    val rootfsVersion: String? = null,
    val rootfsDigest: String? = null,
    val createdAtMs: Long,
    val compression: String,
    val entryCount: Int = 0,
    val includesHome: Boolean = true,
)

data class SnapshotExportResult(
    val archiveFile: File,
    val manifest: RootfsSnapshotManifest,
    val archiveSha256: String,
    val archiveBytes: Long,
)

data class SnapshotFileInfo(
    val file: File,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val expectedSha256: String?,
    val manifest: RootfsSnapshotManifest?,
)

internal object RootfsSnapshotManifestReader {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun encode(manifest: RootfsSnapshotManifest): ByteArray =
        json.encodeToString(RootfsSnapshotManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)

    fun readFirstManifestEntry(input: InputStream, manifestTarPath: String): RootfsSnapshotManifest? {
        val header = ByteArray(512)
        var pendingPaxPath: String? = null
        repeat(4) {
            val read = readFully(input, header)
            if (read < 512 || header.all { it == 0.toByte() }) return null
            val shortName = decodeAscii(header, 0, 100)
            val prefix = decodeAscii(header, 345, 155)
            val fullName = if (prefix.isBlank()) shortName else "$prefix/$shortName"
            val size = decodeAscii(header, 124, 12).trim().toLongOrNull(8) ?: 0L
            val typeFlag = header[156].toInt().toChar()
            val name = pendingPaxPath ?: fullName
            pendingPaxPath = null
            if (typeFlag == 'x') {
                val pax = readEntryPayload(input, size)
                val pathLine = pax.toString(Charsets.UTF_8).lineSequence().firstOrNull { " path=" in it }
                pendingPaxPath = pathLine?.substringAfter(" path=")
                return@repeat
            }
            if (name.trimStart('/') == manifestTarPath) {
                val payload = readEntryPayload(input, size).toString(Charsets.UTF_8)
                return json.decodeFromString(RootfsSnapshotManifest.serializer(), payload)
            }
            skipEntryPayload(input, size)
        }
        return null
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun readEntryPayload(input: InputStream, size: Long): ByteArray {
        val safeSize = size.coerceIn(0L, 1_048_576L).toInt()
        val data = ByteArray(safeSize)
        readFully(input, data)
        val rem = safeSize % 512
        if (rem != 0) skipExact(input, (512 - rem).toLong())
        return data
    }

    private fun skipEntryPayload(input: InputStream, size: Long) {
        val rem = size % 512
        val total = size + if (rem != 0L) 512L - rem else 0L
        skipExact(input, total)
    }

    private fun skipExact(input: InputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(4096)
        while (remaining > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private fun decodeAscii(bytes: ByteArray, offset: Int, len: Int): String {
        var end = (offset + len).coerceAtMost(bytes.size)
        while (end > offset && bytes[end - 1].toInt() == 0) end--
        return String(bytes, offset, end - offset, Charsets.US_ASCII)
    }
}
