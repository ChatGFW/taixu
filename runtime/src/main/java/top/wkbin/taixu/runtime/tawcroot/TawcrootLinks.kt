package top.wkbin.taixu.runtime.tawcroot

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * PRoot `.l2s` 硬链接代理检测与平滑实体化转换器（净室移植自 dsh-Go `TawcrootLinks` 思路）：
 * PRoot 以 `/.l2s/` 下的文件 + 符号链接模拟硬链接，而 `tawcroot` 使用自身 linkstore。
 * 切换开启前扫描并把合法 `.l2s` 符号链接实体化为普通文件，可防止原先由 PRoot 安装的包出现悬空链接。
 */
object TawcrootLinks {
    const val PROOT_L2S_DIR = ".l2s"

    private const val STALE_TEMP_PREFIX = ".tawc-mat-"
    private const val STALE_TEMP_SUFFIX = ".tmp"

    data class Audit(
        val proxySymlinks: Int,
        val danglingProxies: Int,
        val unreadableDirs: Int = 0,
    )

    data class MaterializeResult(
        val materialized: Int,
        val skipped: Int,
        val unreadableDirs: Int = 0,
        val missingObjects: Int = 0,
        val cleanedTemps: Int = 0,
    )

    fun inspectProxies(rootfsDir: File): Audit {
        if (!rootfsDir.isDirectory) return Audit(0, 0)
        val rootCanonical = rootfsDir.canonicalFile.toPath()
        val l2sRoot = rootCanonical.resolve(PROOT_L2S_DIR).normalize()
        var proxies = 0
        var dangling = 0

        val scan = walkRootfs(rootCanonical, l2sRoot) { _, linkTarget ->
            proxies++
            val resolved = resolveWithinL2s(rootCanonical, l2sRoot, linkTarget)
            if (resolved == null || !Files.isRegularFile(resolved)) {
                dangling++
            }
        }
        return Audit(proxySymlinks = proxies, danglingProxies = dangling, unreadableDirs = scan.unreadableDirs)
    }

    fun materializeProxies(rootfsDir: File): MaterializeResult {
        if (!rootfsDir.isDirectory) return MaterializeResult(0, 0)
        val rootCanonical = rootfsDir.canonicalFile.toPath()
        val l2sRoot = rootCanonical.resolve(PROOT_L2S_DIR).normalize()
        var materialized = 0
        var skipped = 0
        var missingObjects = 0

        val scan = walkRootfs(
            rootCanonical = rootCanonical,
            l2sRoot = l2sRoot,
            cleanupStaleTemps = true,
        ) { linkPath, linkTarget ->
            val payload = resolveWithinL2s(rootCanonical, l2sRoot, linkTarget)
            if (payload == null || !Files.isRegularFile(payload)) {
                skipped++
                missingObjects++
                return@walkRootfs
            }
            val ok = runCatching {
                val tmp = Files.createTempFile(linkPath.parent, STALE_TEMP_PREFIX, STALE_TEMP_SUFFIX)
                try {
                    Files.copy(payload, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    Files.delete(linkPath)
                    Files.move(tmp, linkPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } catch (t: Throwable) {
                    Files.deleteIfExists(tmp)
                    throw t
                }
            }.isSuccess
            if (ok) materialized++ else skipped++
        }
        return MaterializeResult(
            materialized = materialized,
            skipped = skipped,
            unreadableDirs = scan.unreadableDirs,
            missingObjects = missingObjects,
            cleanedTemps = scan.cleanedTemps,
        )
    }

    private data class WalkSummary(val unreadableDirs: Int, val cleanedTemps: Int)

    private fun walkRootfs(
        rootCanonical: Path,
        l2sRoot: Path,
        cleanupStaleTemps: Boolean = false,
        onProxy: (linkPath: Path, target: String) -> Unit,
    ): WalkSummary {
        var unreadableDirs = 0
        var cleanedTemps = 0
        Files.walkFileTree(
            rootCanonical,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir.normalize() == l2sRoot) return FileVisitResult.SKIP_SUBTREE
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    unreadableDirs++
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val fileName = file.fileName?.toString().orEmpty()
                    if (cleanupStaleTemps && attrs.isRegularFile &&
                        fileName.startsWith(STALE_TEMP_PREFIX) && fileName.endsWith(STALE_TEMP_SUFFIX)
                    ) {
                        if (runCatching { Files.deleteIfExists(file) }.getOrDefault(false)) {
                            cleanedTemps++
                        }
                        return FileVisitResult.CONTINUE
                    }
                    if (!attrs.isSymbolicLink) return FileVisitResult.CONTINUE
                    val rawTarget = runCatching { Files.readSymbolicLink(file).toString() }.getOrNull()
                        ?: return FileVisitResult.CONTINUE
                    if (rawTarget.contains("/$PROOT_L2S_DIR/")) {
                        onProxy(file, rawTarget)
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return WalkSummary(unreadableDirs = unreadableDirs, cleanedTemps = cleanedTemps)
    }

    private fun resolveWithinL2s(rootCanonical: Path, l2sRoot: Path, rawTarget: String): Path? {
        val normalized = rawTarget.replace('\\', '/')
        val idx = normalized.indexOf("/$PROOT_L2S_DIR/")
        if (idx < 0) return null
        val rel = normalized.substring(idx + "/$PROOT_L2S_DIR/".length).trimStart('/')
        if (rel.isEmpty()) return null
        val candidate = l2sRoot.resolve(rel).normalize()
        if (!candidate.startsWith(l2sRoot) || !candidate.startsWith(rootCanonical)) return null
        return candidate
    }
}
