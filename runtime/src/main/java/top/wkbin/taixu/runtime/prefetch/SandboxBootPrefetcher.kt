package top.wkbin.taixu.runtime.prefetch

import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.runtime.RuntimePathManager

/**
 * 宿主侧沙箱冷启动页缓存预热器（对齐 Twoyi 0.7.5 `BootPrefetch`）：
 * - 在后台 IO 线程对 PRoot 宿主二进制、`libproot-loader.so`、Guest 动态链接器（`ld-linux` / `ld-musl`）、
 *   `libc`、`bash`/`sh`、`/opt/taixu/bin` 常用入口及 `metadata/boot-prefetch.txt` 记录的热点文件发起有界顺序预读；
 * - 通过 64 KiB 顺序块读取触发 Linux VFS `readahead` 填充页缓存，用完立即关闭 FD（不驻留 `MappedByteBuffer`），
 *   不阻塞主线程、不改动任何挂载与文件权限；
 * - 严格限制单文件（16 MiB）、总预算（48 MiB）与文件数（96），同进程每个发行版仅执行一次。
 */
class SandboxBootPrefetcher(
    private val pathManager: RuntimePathManager,
    private val logger: AppLogger? = null,
) {
    data class PrefetchReport(
        val target: String,
        val warmedFiles: Int,
        val warmedBytes: Long,
        val elapsedMs: Long,
        val skippedAlreadyWarm: Boolean = false,
    )

    private val hostWarmed = AtomicBoolean(false)
    private val warmedDistros = ConcurrentHashMap.newKeySet<String>()

    fun prefetchInstalledDistros(): List<PrefetchReport> {
        val distros = pathManager.listInstalledDistroIds()
        if (distros.isEmpty()) {
            return listOf(prefetchHostBinariesOnly())
        }
        return listOf(prefetchOnce(distros.first()))
    }

    fun prefetchHostBinariesOnly(): PrefetchReport {
        if (!hostWarmed.compareAndSet(false, true)) {
            return PrefetchReport("__host__", 0, 0L, 0L, skippedAlreadyWarm = true)
        }
        val started = System.nanoTime()
        val (count, bytes) = warmCandidateFiles(collectHostFiles(), remainingFiles = MAX_FILES, remainingBytes = MAX_TOTAL_BYTES)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        return PrefetchReport("__host__", count, bytes, elapsedMs)
    }

    fun prefetchOnce(distroId: String = "ubuntu"): PrefetchReport {
        val safeId = distroId.lowercase().trim().ifEmpty { "ubuntu" }
        if (!warmedDistros.add(safeId)) {
            return PrefetchReport(safeId, 0, 0L, 0L, skippedAlreadyWarm = true)
        }
        val started = System.nanoTime()
        val candidates = LinkedHashSet<File>()
        if (hostWarmed.compareAndSet(false, true)) {
            candidates.addAll(collectHostFiles())
        }
        if (pathManager.isDistroInstalled(safeId)) {
            candidates.addAll(collectDistroFiles(safeId))
        }
        val (count, bytes) = warmCandidateFiles(candidates, remainingFiles = MAX_FILES, remainingBytes = MAX_TOTAL_BYTES)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        if (count > 0) {
            logger?.i("[BootPrefetch] distro=$safeId 预热完成：files=$count bytes=$bytes elapsed=${elapsedMs}ms")
        }
        return PrefetchReport(safeId, count, bytes, elapsedMs)
    }

    /**
     * 持久化记录该发行版在冷启动阶段访问到的热点相对路径（相对于 `distroDir(distroId)`），
     * 越界路径、`..` 与控制字符一律丢弃。
     */
    fun recordHotPaths(distroId: String, relativePaths: Collection<String>) {
        val safeId = distroId.lowercase().trim().ifEmpty { return }
        val distroRoot = runCatching { pathManager.distroDir(safeId).canonicalFile }.getOrNull() ?: return
        val distroPrefix = distroRoot.path + File.separator
        val sanitized = LinkedHashSet<String>()
        val manifest = manifestFile(safeId)
        if (manifest.isFile) {
            runCatching {
                manifest.useLines { lines ->
                    lines.map { it.trim() }.filter { isSafeRelativeEntry(it) }.take(MAX_RECORDED_PATHS).forEach(sanitized::add)
                }
            }
        }
        for (raw in relativePaths) {
            if (sanitized.size >= MAX_RECORDED_PATHS) break
            val clean = raw.trim().trimStart('/')
            if (!isSafeRelativeEntry(clean)) continue
            val resolved = runCatching { File(distroRoot, clean).canonicalFile }.getOrNull() ?: continue
            if (resolved.path.startsWith(distroPrefix) && resolved.isFile) {
                sanitized.add(resolved.path.removePrefix(distroPrefix).replace('\\', '/'))
            }
        }
        if (sanitized.isEmpty()) return
        runCatching {
            manifest.parentFile?.mkdirs()
            manifest.writeText(sanitized.joinToString("\n") + "\n")
        }
    }

    internal fun manifestFile(distroId: String): File =
        File(pathManager.metadataDir(distroId.lowercase().trim()), MANIFEST_FILE_NAME)

    private fun collectHostFiles(): List<File> {
        val nativeDir = pathManager.bundledProotFile.parentFile
        return buildList {
            add(pathManager.bundledProotFile)
            add(pathManager.bundledProotLoaderFile)
            add(pathManager.bundledProotLoader32File)
            add(pathManager.prootFile)
            add(File(pathManager.binDir, "libtalloc.so.2"))
            add(File(pathManager.binDir, "libandroid-shmem.so"))
            if (nativeDir != null) {
                add(File(nativeDir, "libpty_native.so"))
                add(File(nativeDir, "libtalloc.so"))
            }
        }
    }

    private fun collectDistroFiles(distroId: String): List<File> {
        val distroRoot = runCatching { pathManager.distroDir(distroId).canonicalFile }.getOrNull() ?: return emptyList()
        val distroPrefix = distroRoot.path + File.separator
        val rootfs = pathManager.rootfsDir(distroId)
        val candidates = ArrayList<File>(64)

        for (rel in BUILTIN_GUEST_HOT_PATHS) {
            val f = File(rootfs, rel)
            if (f.isFile) candidates.add(f)
        }
        pathManager.taixuBinDir(distroId).listFiles().orEmpty()
            .filter { it.isFile }
            .take(24)
            .forEach(candidates::add)
        pathManager.taixuScriptsDir(distroId).listFiles().orEmpty()
            .filter { it.isFile }
            .take(12)
            .forEach(candidates::add)

        val manifest = manifestFile(distroId)
        if (manifest.isFile) {
            runCatching {
                manifest.useLines { lines ->
                    lines.map { it.trim() }
                        .filter { isSafeRelativeEntry(it) }
                        .take(MAX_RECORDED_PATHS)
                        .forEach { rel ->
                            candidates.add(File(distroRoot, rel))
                        }
                }
            }
        }

        // Canonical containment check so symlinks inside rootfs cannot trick host into warming arbitrary host files.
        return candidates.mapNotNull { candidate ->
            val canon = runCatching { candidate.canonicalFile }.getOrNull() ?: return@mapNotNull null
            canon.takeIf { it.isFile && it.path.startsWith(distroPrefix) }
        }
    }

    private fun warmCandidateFiles(
        files: Iterable<File>,
        remainingFiles: Int,
        remainingBytes: Long,
    ): Pair<Int, Long> {
        var count = 0
        var totalBytes = 0L
        val buffer = ByteArray(READ_CHUNK_BYTES)
        val seenCanonical = HashSet<String>()
        for (file in files) {
            if (count >= remainingFiles || totalBytes >= remainingBytes) break
            if (!file.isFile || !file.canRead()) continue
            val canonPath = runCatching { file.canonicalPath }.getOrNull() ?: continue
            if (!seenCanonical.add(canonPath)) continue
            val length = file.length()
            if (length <= 0L) continue
            val budgetForFile = min(min(length, MAX_SINGLE_FILE_BYTES), remainingBytes - totalBytes)
            if (budgetForFile <= 0L) continue
            val warmed = warmSingleFile(file, budgetForFile, buffer)
            if (warmed > 0L) {
                count++
                totalBytes += warmed
            }
        }
        return count to totalBytes
    }

    private fun warmSingleFile(file: File, maxBytes: Long, buffer: ByteArray): Long {
        return runCatching {
            FileInputStream(file).use { fis ->
                var readTotal = 0L
                while (readTotal < maxBytes) {
                    val toRead = min(buffer.size.toLong(), maxBytes - readTotal).toInt()
                    val n = fis.read(buffer, 0, toRead)
                    if (n <= 0) break
                    readTotal += n
                }
                readTotal
            }
        }.getOrDefault(0L)
    }

    private fun isSafeRelativeEntry(path: String): Boolean =
        path.isNotBlank() &&
            path.length <= 256 &&
            !path.startsWith("#") &&
            '\u0000' !in path &&
            !path.split('/', '\\').any { it == ".." || it.isEmpty() }

    companion object {
        const val MANIFEST_FILE_NAME = "boot-prefetch.txt"
        const val MAX_FILES = 96
        const val MAX_RECORDED_PATHS = 64
        const val MAX_SINGLE_FILE_BYTES = 16L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 48L * 1024 * 1024
        private const val READ_CHUNK_BYTES = 64 * 1024

        private val BUILTIN_GUEST_HOT_PATHS = listOf(
            "lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
            "usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
            "lib/ld-musl-aarch64.so.1",
            "lib/aarch64-linux-gnu/libc.so.6",
            "usr/lib/aarch64-linux-gnu/libc.so.6",
            "lib/aarch64-linux-gnu/libtinfo.so.6",
            "usr/lib/aarch64-linux-gnu/libtinfo.so.6",
            "lib/aarch64-linux-gnu/libreadline.so.8",
            "usr/lib/aarch64-linux-gnu/libreadline.so.8",
            "bin/bash",
            "usr/bin/bash",
            "bin/sh",
            "usr/bin/sh",
            "bin/dash",
            "usr/bin/env",
            "usr/bin/dirname",
            "usr/bin/uname",
        )
    }
}
