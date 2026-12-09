package top.wkbin.taixu.runtime.proot

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * PRoot 客态路径与宿主文件解析器（净室移植自 dsh-Go `GuestFiles`，适配太墟挂载布局）。
 *
 * 在宿主侧安全解析客态路径（或带物理 rootfs 前缀的路径）：
 * - 按分段规范化 `.` / `..`，防止 `..` 越出客态 `/` 或共享存储边界；
 * - 映射太墟核心挂载目录（`/workspace`、`/root`、`/opt/taixu`、`/tmp`、`/attachments`、`/sdcard`、`/storage`）；
 * - 解包最多 [MAX_LINKS] 层符号链接，将 PRoot `--link2symlink` 产生的宿主绝对链接重定基到客态世界，
 *   并禁止共享存储目录通过符号链接索引应用私有存储。
 */
object ProotGuestPathResolver {
    const val MAX_LINKS = 16
    private const val UNREADABLE_LINK = "\u0000__UNREADABLE_LINK__"

    data class MountLayout(
        val rootfsDir: File,
        val workspaceDir: File? = null,
        val homeDir: File? = null,
        val optDir: File? = null,
        val tmpDir: File? = null,
        val attachmentsDir: File? = null,
        val sharedStorageRoot: File? = null,
    )

    fun resolve(layout: MountLayout, guestOrHostPath: String): File? =
        resolve(layout, guestOrHostPath) { host ->
            val path = host.toPath()
            if (!Files.isSymbolicLink(path)) {
                null
            } else {
                runCatching { Files.readSymbolicLink(path).toString() }.getOrElse { UNREADABLE_LINK }
            }
        }

    internal fun resolve(
        layout: MountLayout,
        guestOrHostPath: String,
        readSymlink: (File) -> String?,
    ): File? {
        if (!guestOrHostPath.startsWith("/")) return null
        val rootPaths = canonicalAndAbsolute(layout.rootfsDir)
        val sharedPaths = layout.sharedStorageRoot?.let(::canonicalAndAbsolute).orEmpty()
        val initialRoot = rootPaths.firstOrNull {
            guestOrHostPath == it || guestOrHostPath.startsWith("$it/")
        }
        val initialGuest = if (initialRoot == null) {
            guestOrHostPath
        } else {
            guestOrHostPath.removePrefix(initialRoot)
        }
        val pending = ArrayDeque(segments(initialGuest))
        val resolved = ArrayList<String>()
        var links = 0

        while (pending.isNotEmpty()) {
            val segment = pending.removeFirst()
            when (segment) {
                "", "." -> continue
                ".." -> {
                    if (resolved.isNotEmpty()) resolved.removeAt(resolved.size - 1)
                    continue
                }
            }
            resolved += segment
            val host = hostOf(layout, resolved)
            val linkTarget = readSymlink(host) ?: continue
            if (linkTarget == UNREADABLE_LINK || ++links > MAX_LINKS) return null

            val inSharedStorage = resolved.firstOrNull() in setOf("sdcard", "storage")
            resolved.removeAt(resolved.size - 1)

            var target = linkTarget
            if (target.startsWith("/")) {
                if (inSharedStorage) {
                    val matchedShared = sharedPaths.firstOrNull { target == it || target.startsWith("$it/") }
                        ?: return null
                    target = target.removePrefix(matchedShared)
                    resolved.clear()
                    resolved += "sdcard"
                } else {
                    val matchedRoot = rootPaths.firstOrNull { target == it || target.startsWith("$it/") }
                    if (matchedRoot != null) {
                        target = target.removePrefix(matchedRoot)
                    } else if (sharedPaths.any { target == it || target.startsWith("$it/") }) {
                        val matchedShared = sharedPaths.first { target == it || target.startsWith("$it/") }
                        val rest = pending.joinToString("/")
                        val direct = if (rest.isEmpty()) File(matchedShared, target.removePrefix(matchedShared).trimStart('/'))
                        else File(File(matchedShared, target.removePrefix(matchedShared).trimStart('/')), rest)
                        return direct.takeIf { it.isFile && it.canRead() }
                    }
                    resolved.clear()
                }
            } else if (inSharedStorage && willEscapeRoot(resolved, target)) {
                return null
            }
            segments(target).reversed().forEach { pending.addFirst(it) }
        }

        val resolvedFile = hostOf(layout, resolved)
        return resolvedFile.takeIf {
            Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) && it.canRead()
        }
    }

    private fun hostOf(layout: MountLayout, segments: List<String>): File {
        if (segments.isEmpty()) return layout.rootfsDir
        val guest = "/" + segments.joinToString("/")
        val mapped = listOfNotNull(
            layout.workspaceDir?.let { "/workspace" to it },
            layout.homeDir?.let { "/root" to it },
            layout.optDir?.let { "/opt/taixu" to it },
            layout.tmpDir?.let { "/tmp" to it },
            layout.attachmentsDir?.let { "/attachments" to it },
            layout.sharedStorageRoot?.let { "/sdcard" to it },
        ).firstOrNull { (mount, _) ->
            guest == mount || guest.startsWith("$mount/")
        }
        if (mapped != null) {
            val (mount, hostBase) = mapped
            val rel = guest.removePrefix(mount).trimStart('/')
            return if (rel.isEmpty()) hostBase else File(hostBase, rel)
        }
        if (layout.sharedStorageRoot != null && (guest == "/storage" || guest.startsWith("/storage/"))) {
            return File(guest)
        }
        return File(layout.rootfsDir, guest.removePrefix("/"))
    }

    private fun canonicalAndAbsolute(dir: File): List<String> =
        listOf(dir.absolutePath, runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }).distinct()

    private fun willEscapeRoot(parentSegments: List<String>, relativeTarget: String): Boolean {
        var depth = parentSegments.size - 1 // first segment is sdcard/storage
        for (seg in segments(relativeTarget)) {
            when (seg) {
                ".", "" -> Unit
                ".." -> if (--depth < 0) return true
                else -> depth++
            }
        }
        return false
    }

    private fun segments(path: String): List<String> =
        path.split('/').filter { it.isNotEmpty() }
}
