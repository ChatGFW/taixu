package top.wkbin.taixu.runtime

import java.nio.file.Path
import java.util.PriorityQueue

/**
 * 扫描期间的多维统计：文件类型、冷热分布、体积分布与 Top N 大文件。
 *
 * 只做计数，不保留文件列表；大文件使用固定容量的小顶堆，内存与文件数无关。
 */
internal class StorageStatsCollector(
    private val now: Long,
    private val displayRoot: Path,
    private val largestLimit: Int = 30,
) {
    private class Counter { var bytes = 0L; var files = 0 }
    private data class Large(val path: Path, val size: Long, val modified: Long, val category: String, val entry: String)

    private val types = linkedMapOf<String, Counter>()
    private val ages = linkedMapOf<String, Counter>()
    private val sizes = linkedMapOf<String, Counter>()
    private val largest = PriorityQueue<Large>(compareBy { it.size })
    var files = 0
        private set
    var directories = 0
        private set

    fun directory() { directories++ }

    fun file(path: Path, size: Long, modified: Long, categoryId: String, entryName: String) {
        files++
        types.getOrPut(typeOf(path.fileName?.toString().orEmpty())) { Counter() }.add(size)
        ages.getOrPut(ageOf(modified)) { Counter() }.add(size)
        sizes.getOrPut(sizeOf(size)) { Counter() }.add(size)
        if (largest.size < largestLimit) {
            largest.add(Large(path, size, modified, categoryId, entryName))
        } else if (size > (largest.peek()?.size ?: 0L)) {
            largest.poll()
            largest.add(Large(path, size, modified, categoryId, entryName))
        }
    }

    private fun Counter.add(size: Long) { bytes += size; files++ }

    fun fileTypes(): List<StorageTypeStat> = TYPE_ORDER.mapNotNull { (id, name) ->
        types[id]?.let { StorageTypeStat(id, name, it.bytes, it.files) }
    }.sortedByDescending { it.bytes }

    fun ageBuckets(): List<StorageAgeStat> = AGE_ORDER.map { (id, name) ->
        val c = ages[id]
        StorageAgeStat(id, name, c?.bytes ?: 0L, c?.files ?: 0)
    }

    fun sizeBuckets(): List<StorageSizeBucket> = SIZE_ORDER.map { (id, name) ->
        val c = sizes[id]
        StorageSizeBucket(id, name, c?.bytes ?: 0L, c?.files ?: 0)
    }

    fun largestFiles(): List<StorageLargeFile> = largest.sortedByDescending { it.size }.map {
        StorageLargeFile(display(it.path), it.size, it.modified, it.category, it.entry)
    }

    /** 去掉应用私有根并把发行版 rootfs 折叠成 `<distro>:/…`，便于在窄屏上辨认。 */
    private fun display(path: Path): String {
        val relative = runCatching { displayRoot.relativize(path).toString() }.getOrDefault(path.toString())
            .replace('\\', '/')
        val match = DISTRO_PATH.matchEntire(relative) ?: return relative
        val (distro, area, rest) = match.destructured
        return when (area) {
            "rootfs" -> "$distro:/$rest"
            "home" -> "$distro:~/$rest"
            else -> "$distro:$area/$rest"
        }
    }

    private fun ageOf(modified: Long): String {
        val days = (now - modified).coerceAtLeast(0L) / DAY_MS
        return when {
            days < 7 -> "week"
            days < 30 -> "month"
            days < 90 -> "quarter"
            days < 365 -> "year"
            else -> "older"
        }
    }

    private fun sizeOf(size: Long): String = when {
        size < 64L * 1024 -> "tiny"
        size < 1024L * 1024 -> "small"
        size < 16L * 1024 * 1024 -> "medium"
        size < 128L * 1024 * 1024 -> "large"
        else -> "huge"
    }

    internal companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private val DISTRO_PATH = Regex("files/linux-runtime/distros/([^/]+)/([^/]+)/(.*)")
        private val TYPE_ORDER = listOf(
            "code" to "源码与脚本", "archive" to "压缩包与安装包", "binary" to "程序与库",
            "model" to "模型与数据库", "media" to "图片与音视频", "document" to "文档与配置",
            "log" to "日志", "other" to "其他文件",
        )
        private val AGE_ORDER = listOf(
            "week" to "7 天内", "month" to "30 天内", "quarter" to "90 天内",
            "year" to "1 年内", "older" to "1 年以上",
        )
        private val SIZE_ORDER = listOf(
            "tiny" to "< 64 KB", "small" to "64 KB – 1 MB", "medium" to "1 – 16 MB",
            "large" to "16 – 128 MB", "huge" to "≥ 128 MB",
        )
        private val CODE = setOf(
            "kt", "kts", "java", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "c", "h", "cc", "cpp", "hpp",
            "rs", "go", "dart", "sh", "bash", "rb", "php", "lua", "pl", "swift", "gradle", "pyc", "class", "vue",
        )
        private val ARCHIVE = setOf(
            "zip", "tar", "gz", "tgz", "xz", "zst", "bz2", "7z", "rar", "deb", "rpm", "apk", "aab",
            "jar", "aar", "whl", "crate", "nupkg", "txplugin",
        )
        private val BINARY = setOf("so", "a", "o", "dex", "oat", "odex", "vdex", "art", "exe", "dll", "wasm", "node")
        private val MODEL = setOf(
            "gguf", "ggml", "safetensors", "onnx", "pt", "pth", "ckpt", "tflite", "db", "sqlite", "sqlite3",
            "db-wal", "db-shm", "wal", "shm", "mdb", "ldb", "npy", "parquet",
        )
        private val MEDIA = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "heic", "mp4", "mkv", "webm", "mov",
            "mp3", "wav", "ogg", "flac", "m4a", "aac", "ttf", "otf", "woff", "woff2",
        )
        private val DOCUMENT = setOf(
            "md", "txt", "pdf", "json", "xml", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties",
            "html", "htm", "css", "csv", "rst", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "lock",
        )
        private val ROTATED_LOG = Regex(".*\\.log(\\.[0-9]+)?(\\.gz)?")

        internal fun typeOf(name: String): String {
            val lower = name.lowercase()
            if (ROTATED_LOG.matches(lower)) return "log"
            val dot = lower.lastIndexOf('.')
            if (dot <= 0 || dot == lower.lastIndex) return "other"
            val ext = lower.substring(dot + 1)
            if (lower.contains(".so.")) return "binary"
            return when (ext) {
                in CODE -> "code"
                in ARCHIVE -> "archive"
                in BINARY -> "binary"
                in MODEL -> "model"
                in MEDIA -> "media"
                in DOCUMENT -> "document"
                else -> "other"
            }
        }
    }
}
