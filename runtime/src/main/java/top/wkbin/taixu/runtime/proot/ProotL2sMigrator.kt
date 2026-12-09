package top.wkbin.taixu.runtime.proot

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.SecureRandom

/**
 * 将 PRoot `--link2symlink` 在 [storeRelativePath]（太墟默认为 `<rootfs>/.l2s`）下模拟出的
 * 伪硬链符号链条物化为真实文件（净室移植自 dsh-Go `L2sMigration`）。
 *
 * 每组存储文件 N1..Nk 会先复制为临时文件 `COPY_ATTRIBUTES` 并执行 [flush]，再逐个原子替换 N1..Nk-1，
 * 最后把真实仓库文件直接 rename 覆盖 Nk 并删除中间链接与孤立存储项；任意时刻中断均可幂等续跑。
 */
class ProotL2sMigrator(
    rootfs: File,
    private val flush: () -> Unit = {},
    private val freeBytes: () -> Long = { rootfs.usableSpace },
    guestBinds: Collection<String> = emptyList(),
    private val within: File? = null,
    private val storeRelativePath: String = DEFAULT_STORE_RELATIVE_PATH,
    relocatedStore: File? = null,
) {
    sealed class Result {
        data class Done(
            val materializedLinks: Int,
            val removedOrphans: Int,
            val reclaimedBytes: Long = 0L,
        ) : Result()

        data class NotEnoughSpace(val needBytes: Long, val freeBytes: Long) : Result()
    }

    data class StoreSummary(
        val present: Boolean,
        val isSymlinkHazard: Boolean,
        val entryCount: Int,
        val totalBytes: Long,
        val leftoverTempCount: Int,
    )

    private class Group(
        val stored: Path,
        val names: MutableList<Path> = ArrayList(),
        val chain: MutableSet<Path> = HashSet(),
    )

    private val root: Path = rootfs.canonicalFile.toPath()
    private val rootPath: String = root.toString()
    private val originalStore: Path = storeRelativePath.split('/').filter { it.isNotEmpty() }
        .fold(root) { acc, seg -> acc.resolve(seg) }
    private val store: Path = relocatedStore?.toPath()?.toAbsolutePath()?.normalize() ?: originalStore
    private val random = SecureRandom()
    private val binds: Set<Path> = guestBinds.filter { it.startsWith("/") }
        .map { root.resolve(it.trimStart('/')).normalize() }
        .filter { it.startsWith(root) && it != root }
        .toSet()

    fun run(onSlow: () -> Unit = {}, beforeRename: () -> Unit = {}): Result {
        val hasStore = Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)
        if (!hasStore && within == null) return Result.Done(0, 0, 0L)

        val started = System.nanoTime()
        var slowReported = false
        fun tick() {
            if (!slowReported && System.nanoTime() - started > SLOW_NANOS) {
                slowReported = true
                onSlow()
            }
        }

        val groups = LinkedHashMap<Path, Group>()
        var keepOrphans = false
        val danglingNames = HashMap<String, MutableList<Path>>()
        var incompleteScan = false
        val start = within?.toPath()?.toAbsolutePath()?.normalize() ?: root

        Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir == store || dir in binds) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                if (file in binds) return FileVisitResult.CONTINUE
                if (binds.any { it.startsWith(file) }) {
                    if (within != null) return FileVisitResult.CONTINUE
                    incompleteScan = true
                    return FileVisitResult.TERMINATE
                }
                throw exc
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                tick()
                if (attrs.isSymbolicLink) {
                    val destination = resolveLinkTarget(file)
                    val through = if (hasStore) traceStoreChain(destination) else null
                    if (through != null) {
                        groups.getOrPut(through.last()) { Group(through.last()) }.apply {
                            names.add(file)
                            chain += through.dropLast(1)
                        }
                    } else if (destination.parent == store) {
                        if (within != null && !Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) {
                            throw IOException("could not resolve PRoot link: $file")
                        }
                        val backing = plainBacking(destination)
                        if (backing != null && Files.notExists(backing, LinkOption.NOFOLLOW_LINKS)) {
                            danglingNames.getOrPut(destination.fileName.toString()) { ArrayList() }.add(file)
                        } else {
                            keepOrphans = true
                        }
                    }
                } else if (attrs.isRegularFile && TEMP_PATTERN.matches(file.fileName.toString())) {
                    Files.deleteIfExists(file)
                }
                return FileVisitResult.CONTINUE
            }
        })

        if (within == null && danglingNames.isNotEmpty()) {
            Files.newDirectoryStream(store).use { entries ->
                for (entry in entries) {
                    val stem = backingStem(entry)
                    val isLink = Files.isSymbolicLink(entry)
                    val mayRecover = when {
                        stem != null && stem in danglingNames -> true
                        isLink -> plainBacking(entry) == null
                        else -> stem == null || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                    }
                    if (!mayRecover) continue
                    keepOrphans = true
                    val stored = if (isLink) {
                        traceStoreChain(entry)?.last() ?: return Result.Done(0, 0, 0L)
                    } else {
                        entry
                    }
                    groups.remove(stored)
                }
            }
        }

        if (within == null) {
            if (incompleteScan) return Result.Done(0, 0, 0L)
            val need = groups.values.sumOf { alignedBlocks(Files.size(it.stored)) * maxOf(0, it.names.size - 1) }
            if (need > 0L) {
                val free = freeBytes()
                if (free < need + MARGIN_BYTES) return Result.NotEnoughSpace(need, free)
            }
        }

        var links = 0
        val batch = ArrayList<Group>()
        var batchFiles = 0
        var batchBytes = 0L

        fun copyTargets(group: Group): List<Path> =
            if (within == null) group.names.dropLast(1) else group.names

        fun commitBatch() {
            if (batch.isEmpty()) return
            val stagedCopies = ArrayList<Pair<Path, Path>>()
            var renamedCount = 0
            try {
                for (group in batch) {
                    for (name in copyTargets(group)) {
                        tick()
                        val temp = name.resolveSibling("$TEMP_PREFIX%016x.tmp".format(random.nextLong()))
                        Files.copy(group.stored, temp, StandardCopyOption.COPY_ATTRIBUTES)
                        stagedCopies += temp to name
                    }
                }
                if (stagedCopies.isNotEmpty()) flush()
                for (group in batch) {
                    repeat(copyTargets(group).size) {
                        val (temp, targetName) = stagedCopies[renamedCount]
                        beforeRename()
                        atomicMove(temp, targetName)
                        renamedCount++
                        links++
                    }
                    if (within == null) {
                        beforeRename()
                        atomicMove(group.stored, group.names.last())
                        links++
                        for (intermediate in group.chain) Files.deleteIfExists(intermediate)
                    }
                }
            } finally {
                for (idx in renamedCount until stagedCopies.size) {
                    runCatching { Files.deleteIfExists(stagedCopies[idx].first) }
                }
            }
            batch.clear()
            batchFiles = 0
            batchBytes = 0L
        }

        for (group in groups.values.sortedBy { it.stored }) {
            group.names.sort()
            batch += group
            val copies = copyTargets(group).size
            batchFiles += copies
            batchBytes += alignedBlocks(Files.size(group.stored)) * copies
            if (batchFiles >= BATCH_FILES || batchBytes >= BATCH_BYTES) commitBatch()
        }
        commitBatch()

        if (within != null || keepOrphans) return Result.Done(links, 0, 0L)

        val entries = Files.newDirectoryStream(store).use { it.toList() }
        val leftover = entries.filterNot { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
            .sortedByDescending { Files.isSymbolicLink(it) }
        for (names in danglingNames.values) {
            for (name in names) Files.deleteIfExists(name)
        }
        if (leftover.any { Files.isSymbolicLink(it) }) flush()
        var reclaimed = 0L
        for (entry in leftover) {
            if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                reclaimed += runCatching { Files.size(entry) }.getOrDefault(0L)
            }
            Files.deleteIfExists(entry)
        }
        return Result.Done(links, leftover.size, reclaimed)
    }

    private fun plainBacking(intermediate: Path): Path? {
        if (!Files.isSymbolicLink(intermediate)) return null
        val backing = resolveLinkTarget(intermediate)
        return backing.takeIf { it.parent == store && backingStem(it) == intermediate.fileName.toString() }
    }

    private fun backingStem(entry: Path): String? =
        PLAIN_BACKING.matchEntire(entry.fileName.toString())?.groupValues?.get(1)

    private fun traceStoreChain(first: Path): List<Path>? {
        val chain = ArrayList<Path>()
        var current = first
        while (current.parent == store && chain.size < MAX_HOPS) {
            chain.add(current)
            val attrs = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                return null
            }
            if (attrs.isRegularFile) return chain
            if (!attrs.isSymbolicLink) return null
            current = resolveLinkTarget(current)
        }
        return null
    }

    private fun resolveLinkTarget(link: Path): Path {
        val rawTarget = Files.readSymbolicLink(link).toString()
        val destination = when {
            !rawTarget.startsWith("/") -> link.resolveSibling(rawTarget)
            rawTarget == rootPath || rawTarget.startsWith("$rootPath/") -> Paths.get(rawTarget)
            else -> Paths.get(rootPath + rawTarget)
        }.normalize()
        return if (destination.parent == originalStore) store.resolve(destination.fileName) else destination
    }

    private fun atomicMove(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val DEFAULT_STORE_RELATIVE_PATH = ".l2s"
        const val TEMP_PREFIX = ".taixu-l2s-"
        val TEMP_PATTERN = Regex("""\.taixu-l2s-[0-9a-f]{16}\.tmp""")
        private val PLAIN_BACKING = Regex("""(\.l2s\.(?!\.l2s\.).+[0-9]{4})\.[0-9]{4}""")
        const val MARGIN_BYTES = 128L shl 20
        private const val SLOW_NANOS = 500_000_000L
        private const val MAX_HOPS = 40
        private const val BATCH_FILES = 2000
        private const val BATCH_BYTES = 256L shl 20

        private fun alignedBlocks(size: Long): Long = 4096L + ((size + 4095L) / 4096L) * 4096L

        fun inspectStore(
            rootfs: File,
            storeRelativePath: String = DEFAULT_STORE_RELATIVE_PATH,
        ): StoreSummary {
            if (!rootfs.isDirectory) {
                return StoreSummary(present = false, isSymlinkHazard = false, entryCount = 0, totalBytes = 0L, leftoverTempCount = 0)
            }
            val rootPath = rootfs.canonicalFile.toPath()
            val storePath = storeRelativePath.split('/').filter { it.isNotEmpty() }
                .fold(rootPath) { acc, seg -> acc.resolve(seg) }
            val isSymlink = Files.isSymbolicLink(storePath)
            if (isSymlink) {
                return StoreSummary(present = true, isSymlinkHazard = true, entryCount = 0, totalBytes = 0L, leftoverTempCount = 0)
            }
            if (!Files.isDirectory(storePath, LinkOption.NOFOLLOW_LINKS)) {
                return StoreSummary(present = false, isSymlinkHazard = false, entryCount = 0, totalBytes = 0L, leftoverTempCount = 0)
            }
            var entries = 0
            var bytes = 0L
            Files.newDirectoryStream(storePath).use { stream ->
                for (entry in stream) {
                    entries++
                    if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        bytes += runCatching { Files.size(entry) }.getOrDefault(0L)
                    }
                }
            }
            var temps = 0
            runCatching {
                Files.walkFileTree(rootPath, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                        if (dir == storePath || attrs.isSymbolicLink) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile && TEMP_PATTERN.matches(file.fileName.toString())) temps++
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
                })
            }
            return StoreSummary(
                present = true,
                isSymlinkHazard = false,
                entryCount = entries,
                totalBytes = bytes,
                leftoverTempCount = temps,
            )
        }
    }
}
