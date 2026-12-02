package top.wkbin.taixu.runtime.proot

import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/**
 * 安全清理 PRoot 进程异常退出遗留的 `proot-<pid>-XXXXXX` 临时胶水目录。
 *
 * 使用 [SecureDirectoryStream] + `NOFOLLOW_LINKS` + `fileKey()` 同目录校验防止符号链接/目录替换竞态，
 * 并仅在确认对应宿主 PID 已消失时删除，避免误伤正在运行的 PRoot 会话。
 */
internal object ProotTempFilesCleaner {
    private val PROOT_TMP_DIR_NAME = Regex("""proot-([1-9][0-9]*)-[A-Za-z0-9]{6}""")

    data class PruneResult(val removed: Int, val incomplete: Boolean, val freedBytes: Long = 0L)

    /**
     * 只读统计宿主 PID 已消失的 `proot-<pid>-XXXXXX` 残留目录内普通文件总字节数。
     * 默认仅在底层文件系统支持 [SecureDirectoryStream]（Android/Linux）时计入可清理容量，保证与 [prune] 一致。
     */
    fun inspectStaleBytes(
        directory: File,
        requireSecureStream: Boolean = true,
        isProcessGone: (Int) -> Boolean = ::isPidGoneInProc,
    ): Long {
        if (!directory.isDirectory) return 0L
        val path = directory.toPath()
        if (Files.isSymbolicLink(path)) return 0L
        val parent = path.parent ?: return 0L
        if (requireSecureStream) {
            val supported = runCatching {
                Files.newDirectoryStream(parent).use { it is SecureDirectoryStream<*> }
            }.getOrDefault(false)
            if (!supported) return 0L
        }
        var bytes = 0L
        val children = directory.listFiles().orEmpty()
        for (child in children) {
            val pid = PROOT_TMP_DIR_NAME.matchEntire(child.name)
                ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath) || !Files.isDirectory(childPath, NOFOLLOW_LINKS)) continue
            val pidGone = runCatching { isProcessGone(pid) }.getOrDefault(false)
            if (!pidGone) continue
            runCatching {
                Files.walkFileTree(childPath, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                        if (attrs.isSymbolicLink) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile && !attrs.isSymbolicLink) bytes += attrs.size()
                        return FileVisitResult.CONTINUE
                    }
                })
            }
        }
        return bytes
    }

    fun prune(directory: File, isProcessGone: (Int) -> Boolean = ::isPidGoneInProc): PruneResult {
        var removed = 0
        var freedBytes = 0L
        var incomplete = false
        try {
            val path = directory.toPath()
            val parent = path.parent ?: return PruneResult(0, incomplete = true)
            val expectedParent = Files.readAttributes(parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!expectedParent.isDirectory) return PruneResult(0, incomplete = true)
            Files.newDirectoryStream(parent).use { opened ->
                val parentStream = opened as? SecureDirectoryStream<Path> ?: return PruneResult(0, incomplete = true)
                if (!sameDirectory(expectedParent, parentStream.readAttrs())) return PruneResult(0, incomplete = true)
                parentStream.newDirectoryStream(path.fileName, NOFOLLOW_LINKS).use { tempStream ->
                    for (entry in tempStream) {
                        val name = entry.fileName
                        val pid = PROOT_TMP_DIR_NAME.matchEntire(name.toString())
                            ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: continue
                        try {
                            val expected = tempStream.readAttrs(name)
                            if (!expected.isDirectory || expected.fileKey() == null) continue
                            var entryFreed = 0L
                            val emptied = tempStream.newDirectoryStream(name, NOFOLLOW_LINKS).use { childStream ->
                                val pidGone = runCatching { isProcessGone(pid) }.getOrDefault(false)
                                if (!sameDirectory(expected, childStream.readAttrs()) ||
                                    !pidGone ||
                                    !sameDirectory(expected, tempStream.readAttrs(name))
                                ) {
                                    false
                                } else {
                                    entryFreed = clearRecursive(childStream)
                                    true
                                }
                            }
                            if (emptied && sameDirectory(expected, tempStream.readAttrs(name))) {
                                tempStream.deleteDirectory(name)
                                removed++
                                freedBytes += entryFreed
                            }
                        } catch (_: NoSuchFileException) {
                            // 已被其他清理或进程自身回收
                        } catch (_: IOException) {
                            incomplete = true
                        } catch (_: SecurityException) {
                            incomplete = true
                        }
                    }
                }
            }
        } catch (_: NoSuchFileException) {
            return PruneResult(0, incomplete = false)
        } catch (_: IOException) {
            incomplete = true
        } catch (_: SecurityException) {
            incomplete = true
        } catch (_: UnsupportedOperationException) {
            incomplete = true
        } catch (_: DirectoryIteratorException) {
            incomplete = true
        }
        return PruneResult(removed, incomplete, freedBytes)
    }

    internal fun isPidGoneInProc(pid: Int): Boolean {
        val procRoot = File("/proc")
        if (!procRoot.isDirectory) return false
        val pidDir = File(procRoot, pid.toString())
        if (!pidDir.exists()) return true
        val state = runCatching {
            File(pidDir, "stat").readText().substringAfterLast(") ", "").firstOrNull()
        }.getOrNull()
        return state == 'Z' || state == 'X'
    }

    private fun sameDirectory(expected: BasicFileAttributes, actual: BasicFileAttributes): Boolean =
        expected.isDirectory && actual.isDirectory && expected.fileKey() != null && expected.fileKey() == actual.fileKey()

    private fun SecureDirectoryStream<Path>.readAttrs(name: Path? = null): BasicFileAttributes =
        (if (name == null) {
            getFileAttributeView(BasicFileAttributeView::class.java)
        } else {
            getFileAttributeView(name, BasicFileAttributeView::class.java, NOFOLLOW_LINKS)
        }).readAttributes()

    private fun clearRecursive(directory: SecureDirectoryStream<Path>): Long {
        var freed = 0L
        for (entry in directory) {
            val name = entry.fileName
            val expected = directory.readAttrs(name)
            if (expected.isDirectory) {
                directory.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
                    if (!sameDirectory(expected, child.readAttrs())) {
                        throw IOException("proot temp subdirectory changed during cleanup")
                    }
                    freed += clearRecursive(child)
                }
                if (!sameDirectory(expected, directory.readAttrs(name))) {
                    throw IOException("proot temp subdirectory replaced before unlink")
                }
                directory.deleteDirectory(name)
            } else {
                if (expected.isRegularFile) freed += expected.size()
                directory.deleteFile(name)
            }
        }
        return freed
    }
}
