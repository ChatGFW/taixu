package top.wkbin.taixu.runtime

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    val activeSource: String? = null,
    val resumedBytes: Long = 0L,
) {
    val fraction: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { downloadedBytes.toFloat() / it }

    val downloadedMegabytes: Long
        get() = downloadedBytes / BYTES_PER_MB

    val totalMegabytes: Long?
        get() = totalBytes?.let { it / BYTES_PER_MB }

    fun formattedSpeed(): String? {
        val bps = bytesPerSecond?.takeIf { it > 0L } ?: return null
        return when {
            bps >= BYTES_PER_MB -> String.format("%.1f MB/s", bps.toDouble() / BYTES_PER_MB)
            bps >= 1024L -> String.format("%.0f KB/s", bps.toDouble() / 1024.0)
            else -> "$bps B/s"
        }
    }

    fun formattedEta(): String? {
        val sec = etaSeconds?.takeIf { it >= 0L } ?: return null
        return when {
            sec >= 3600L -> "${sec / 3600}h ${(sec % 3600) / 60}m"
            sec >= 60L -> "${sec / 60}m ${sec % 60}s"
            else -> "${sec}s"
        }
    }

    fun formatDetail(): String {
        val base = totalMegabytes?.let { "$downloadedMegabytes / $it MB" }
            ?: "已下载 $downloadedMegabytes MB"
        val extras = buildList {
            formattedSpeed()?.let { add(it) }
            formattedEta()?.let { add("剩余 $it") }
            activeSource?.takeIf { it.isNotBlank() }?.let { add(it) }
            val resumedMb = resumedBytes / BYTES_PER_MB
            if (resumedMb > 0L) add("已续传 $resumedMb MB")
        }
        return if (extras.isEmpty()) base else "$base · ${extras.joinToString(" · ")}"
    }

    companion object {
        private const val BYTES_PER_MB = 1024L * 1024L
    }
}
