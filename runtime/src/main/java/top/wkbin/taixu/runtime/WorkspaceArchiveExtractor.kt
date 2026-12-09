package top.wkbin.taixu.runtime

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import top.wkbin.taixu.core.common.files.SafeFileTree

/**
 * Extracts a ZIP archive into [directory] through an isolated staging directory.
 * Rejects traversal entries, oversized entries, and non-ZIP filenames, and honours [checkActive]
 * so caller cancellation aborts extraction promptly and cleans up staging files.
 */
internal fun extractWorkspaceArchive(
    input: InputStream,
    fileName: String,
    directory: File,
    stagingDirName: String,
    maxEntries: Int,
    maxEntryBytes: Long,
    maxTotalBytes: Long,
    checkActive: () -> Unit = {},
    onProgress: ((extractedEntries: Int, extractedBytes: Long) -> Unit)? = null,
) {
    require(fileName.endsWith(".zip", ignoreCase = true)) { "本地导入目前仅支持 ZIP 项目压缩包" }
    val directoryCanonical = directory.canonicalFile
    val staging = File(directoryCanonical, stagingDirName).canonicalFile
    check(isInsideRoot(directoryCanonical, staging)) { "导入暂存目录越界" }
    SafeFileTree.delete(staging)
    check(staging.mkdirs()) { "无法创建导入暂存目录" }
    var entryCount = 0
    var totalBytes = 0L
    var lastProgressAt = 0L
    var lastProgressEntries = 0
    fun reportProgress(force: Boolean = false) {
        if (onProgress == null) return
        val now = System.currentTimeMillis()
        if (force || entryCount - lastProgressEntries >= 16 || now - lastProgressAt >= 60L) {
            lastProgressAt = now
            lastProgressEntries = entryCount
            onProgress(entryCount, totalBytes)
        }
    }
    try {
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                checkActive()
                val entry = zip.nextEntry ?: break
                var normalizedName = entry.name.replace('\\', '/')
                while (normalizedName.startsWith("/") || normalizedName.startsWith("./")) {
                    normalizedName = if (normalizedName.startsWith("/")) {
                        normalizedName.removePrefix("/")
                    } else {
                        normalizedName.removePrefix("./")
                    }
                }
                if ((normalizedName.isBlank() || normalizedName == ".") && entry.isDirectory) {
                    zip.closeEntry()
                    continue
                }
                entryCount++
                require(entryCount <= maxEntries) { "压缩包文件数量过多" }
                require(normalizedName.isNotBlank() && normalizedName != ".") { "压缩包包含空路径" }
                require(normalizedName.split('/').none { it == ".." }) { "压缩包包含越界路径：${entry.name}" }
                val target = File(staging, normalizedName).canonicalFile
                require(isInsideRoot(staging, target) && target != staging) { "压缩包包含越界路径：${entry.name}" }
                if (entry.isDirectory) {
                    check(target.isDirectory || target.mkdirs()) { "无法创建目录：${entry.name}" }
                } else {
                    check(target.parentFile?.isDirectory == true || target.parentFile?.mkdirs() == true) {
                        "无法创建目录：${entry.name}"
                    }
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var entryBytes = 0L
                        while (true) {
                            checkActive()
                            val read = zip.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            totalBytes += read
                            require(entryBytes <= maxEntryBytes) { "压缩包单个文件过大：${entry.name}" }
                            require(totalBytes <= maxTotalBytes) { "压缩包解压后体积过大" }
                            output.write(buffer, 0, read)
                            reportProgress()
                        }
                    }
                }
                zip.closeEntry()
                reportProgress()
            }
        }
        require(entryCount > 0) { "项目压缩包为空" }
        reportProgress(force = true)
        val meaningful = staging.listFiles().orEmpty().filterNot { it.name == "__MACOSX" }
        val contentRoot = meaningful.singleOrNull()?.takeIf { it.isDirectory } ?: staging
        val children = contentRoot.listFiles().orEmpty().filterNot { it.name == "__MACOSX" }
        require(children.isNotEmpty()) { "项目压缩包没有可导入的文件" }
        children.forEach { child ->
            checkActive()
            val destination = File(directoryCanonical, child.name).canonicalFile
            check(isInsideRoot(directoryCanonical, destination) && !destination.exists()) { "导入文件冲突：${child.name}" }
            check(child.renameTo(destination)) { "无法写入导入文件：${child.name}" }
        }
    } finally {
        SafeFileTree.delete(staging)
    }
}

private fun isInsideRoot(root: File, candidate: File): Boolean =
    candidate.absolutePath == root.absolutePath ||
        candidate.absolutePath.startsWith(root.absolutePath + File.separator)
