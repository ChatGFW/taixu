package top.wkbin.taixu.runtime

import android.content.Context
import android.os.Process
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.runtime.proot.ProotMountLayout
import top.wkbin.taixu.runtime.proot.ProotTempFilesCleaner

/**
 * 每个文件按最长路径规则只归属一次。扫描结果同时产生清理计划；执行不解析 UI ID 为路径，
 * 不递归删除目录，也不删除扫描后新增、修改或替换的文件。未知数据始终保留在所属类别。
 * 归属规则见 [StorageRuleSet]，多维统计见 [StorageStatsCollector]。
 */
class StorageManager(
    private val context: Context,
    private val pathManager: RuntimePathManager,
    private val runtime: Lazy<LinuxRuntime>,
) {
    private data class Target(val path: Path, val size: Long, val modified: FileTime, val key: Any?)
    private data class Plan(val rule: StorageRule, val targets: List<Target>)
    private class Tally { var bytes = 0L; var files = 0; var newest = 0L }
    private val mutex = Mutex()
    private var plans: Map<String, Plan> = emptyMap()
    private var inspected = false

    suspend fun inspect(): StorageUsage = withContext(Dispatchers.IO) { mutex.withLock { scan() } }

    private suspend fun scan(): StorageUsage {
        inspected = false
        plans = emptyMap()
        val now = System.currentTimeMillis()
        val coroutine = currentCoroutineContext()
        val rules = StorageRuleSet(context, pathManager, ::storagePath, ::children).build().sortedByDescending { it.root.nameCount }
        val totals = mutableMapOf<StorageRule, Tally>()
        val targets = mutableMapOf<StorageRule, MutableList<Target>>()
        val warnings = mutableListOf<String>()
        val seenKeys = mutableSetOf<Any>()
        val roots = managedRoots()
        val stats = StorageStatsCollector(now, storagePath(context.filesDir.parentFile!!))
        val mountCandidates = children(pathManager.distrosDir).filter { it.isDirectory }
            .flatMap { ProotMountLayout.placeholderCandidates(pathManager.rootfsDir(it.name)) }.toSet()
        val excludedMountPoints = mutableSetOf<Path>()
        fun excludeMountPoint(path: Path): Boolean {
            if (path !in mountCandidates || !safePath(path)) return false
            val stat = runCatching { Os.lstat(path.toString()) }.getOrNull() ?: return false
            val excluded = ProotMountLayout.isRestrictedPlaceholder(
                path, mountCandidates, OsConstants.S_ISDIR(stat.st_mode), stat.st_mode and 0xFFF,
                stat.st_uid, Process.myUid(),
            )
            if (excluded) excludedMountPoints.add(path)
            return excluded
        }
        for (root in roots) {
            if (!safePath(root) || !Files.exists(root, NOFOLLOW_LINKS)) continue
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    coroutine.ensureActive()
                    if (excludeMountPoint(dir)) return FileVisitResult.SKIP_SUBTREE
                    stats.directory()
                    return FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    coroutine.ensureActive()
                    if (!attrs.isRegularFile || attrs.isSymbolicLink) return FileVisitResult.CONTINUE
                    // 同一 inode 的硬链接只计一次，也不作为可释放文件（仍可能有其他链接）。
                    val key = attrs.fileKey()
                    if (key != null && !seenKeys.add(key)) return FileVisitResult.CONTINUE
                    val rule = rules.firstOrNull { file.startsWith(it.root) } ?: return FileVisitResult.CONTINUE
                    val modified = attrs.lastModifiedTime().toMillis()
                    totals.getOrPut(rule) { Tally() }.apply {
                        bytes += attrs.size(); files++; if (modified > newest) newest = modified
                    }
                    stats.file(file, attrs.size(), modified, rule.category, rule.name)
                    if (eligible(rule, file, attrs, now) && singleLink(file)) {
                        targets.getOrPut(rule) { mutableListOf() }.add(Target(file, attrs.size(), attrs.lastModifiedTime(), key))
                    }
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, exc: IOException?): FileVisitResult {
                    if (excludeMountPoint(file)) return FileVisitResult.CONTINUE
                    if (warnings.size < 20) warnings.add(scanFailureDetails(file, exc))
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null && excludeMountPoint(dir)) return FileVisitResult.CONTINUE
                    if (exc != null && warnings.size < 20) warnings.add(scanFailureDetails(dir, exc))
                    return FileVisitResult.CONTINUE
                }
            })
        }
        val tmpPath = storagePath(pathManager.tmpDir)
        val staleProotBytes = ProotTempFilesCleaner.inspectStaleBytes(pathManager.tmpDir)
        val entries = totals.map { (rule, tally) ->
            val isProotTmp = rule.root == tmpPath && staleProotBytes > 0L
            val reclaimable = if (isProotTmp) staleProotBytes else targets[rule].orEmpty().sumOf { it.size }
            val risk = if (isProotTmp) StorageRiskLevel.SAFE else rule.risk
            val hint = if (isProotTmp) "可安全清理宿主进程已退出的 proot-<pid>-* 残留目录；运行中会话不受影响" else rule.hint
            rule to StorageEntry(
                id = rule.id, name = rule.name, detail = hint, bytes = tally.bytes,
                cleanable = reclaimable > 0, riskLevel = risk, cleanupHint = hint,
                path = rule.root.toString(), reclaimableBytes = reclaimable,
                group = rule.group, fileCount = tally.files, newestModified = tally.newest,
            )
        }
        val categories = STORAGE_CATEGORY_INFO.map { (id, info) ->
            val children = entries.filter { it.first.category == id }.map { it.second }.sortedByDescending { it.bytes }
            val cleanable = children.filter { it.cleanable }
            StorageCategory(
                id = id, name = info.first, description = info.second, bytes = children.sumOf { it.bytes },
                cleanable = cleanable.isNotEmpty(),
                riskLevel = cleanable.maxByOrNull { it.riskLevel.ordinal }?.riskLevel ?: StorageRiskLevel.READONLY,
                cleanupHint = "仅处理下列可清理项中扫描时已存在且未改变的文件。依赖需重新下载，项目缓存需重新生成；使用中的环境请先停止。",
                entries = children, reclaimableBytes = children.sumOf { it.reclaimableBytes },
                fileCount = children.sumOf { it.fileCount },
            )
        }
        plans = targets.mapKeys { it.key.id }.mapValues { (id, files) -> Plan(rules.first { it.id == id }, files.toList()) }
        inspected = true
        return StorageUsage(
            availableBytes = availableBytes(), deviceTotalBytes = totalBytes(),
            categories = categories, scannedAt = now, scanWarnings = warnings,
            excludedMountPointCount = excludedMountPoints.size,
            safeCleanableBytes = entries.filter { it.second.riskLevel == StorageRiskLevel.SAFE }.sumOf { it.second.reclaimableBytes },
            cautionCleanableBytes = entries.filter { it.second.riskLevel == StorageRiskLevel.CAUTION }.sumOf { it.second.reclaimableBytes },
            projectCleanableBytes = entries.filter { it.first.cleanup == StorageCleanup.PROJECT_CACHE }.sumOf { it.second.reclaimableBytes },
            totalFiles = stats.files, totalDirectories = stats.directories,
            scanDurationMs = System.currentTimeMillis() - now,
            fileTypes = stats.fileTypes(), ageBuckets = stats.ageBuckets(),
            sizeBuckets = stats.sizeBuckets(), largestFiles = stats.largestFiles(),
        )
    }

    private fun children(dir: File): List<File> = if (safePath(storagePath(dir))) dir.listFiles().orEmpty().filter {
        !Files.isSymbolicLink(it.toPath())
    } else emptyList()

    /** lstat inspects the entry itself, including dangling links, without following its target. */
    private fun scanFailureDetails(path: Path, error: IOException?): String = buildString {
        append("未完整读取：").append(path)
        append("\n错误：").append(error?.javaClass?.simpleName ?: "未知读取错误")
        (error as? FileSystemException)?.reason?.takeIf { it.isNotBlank() }?.let {
            append(" · ").append(it)
        }
        // Mirrors the useful metadata inspection in MTDataFilesProvider, not its SAF export.
        // No chmod: a scan must not alter guest permissions or expose app-private files.
        runCatching {
            val stat = Os.lstat(path.toString())
            append("\n权限：").append(Integer.toOctalString(stat.st_mode and 0xFFF))
            append(" · UID：").append(stat.st_uid).append(" · GID：").append(stat.st_gid)
            append(" · 应用 UID：").append(Process.myUid())
            if (OsConstants.S_ISLNK(stat.st_mode)) {
                append("\n链接目标：").append(Os.readlink(path.toString()))
            } else if (OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid()) {
                val needed = OsConstants.S_IRUSR or OsConstants.S_IXUSR
                if (stat.st_mode and needed != needed) {
                    append("\n该目录的所有者权限缺少读取或进入权限；与共享存储授权不同。")
                }
            }
        }.onFailure {
            append("\n元数据读取失败：").append(it.javaClass.simpleName)
            it.message?.let { message -> append(" · ").append(message) }
        }
    }

    /** Resolve only the trusted Android app root alias, never an arbitrary child symlink. */
    private fun storagePath(file: File): Path {
        val appRoot = context.filesDir.parentFile!!
        val logicalRoot = appRoot.toPath().toAbsolutePath().normalize()
        val path = file.toPath().toAbsolutePath().normalize()
        return if (path.startsWith(logicalRoot)) appRoot.canonicalFile.toPath().resolve(logicalRoot.relativize(path)) else path
    }

    private fun managedRoots(): List<Path> {
        val paths = listOfNotNull(context.filesDir.parentFile, context.getDatabasePath("taixu.db").parentFile,
            runCatching { context.cacheDir }.getOrNull(), runCatching { context.codeCacheDir }.getOrNull())
            .map(::storagePath).distinct().sortedBy { it.nameCount }
        return paths.filter { path -> paths.none { it != path && path.startsWith(it) } }
    }

    /** 检查全部祖先，不能仅检查叶子链接；PRoot 内的绝对/相对链接均不遍历。 */
    private fun safePath(path: Path): Boolean {
        var cursor: Path? = path.toAbsolutePath().normalize()
        while (cursor != null) {
            if (Files.isSymbolicLink(cursor)) return false
            cursor = cursor.parent
        }
        return true
    }

    private fun singleLink(path: Path): Boolean = try {
        (Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) as Number).toInt() == 1
    } catch (_: UnsupportedOperationException) {
        // Windows 单元测试文件系统不提供 unix 属性；Android/Linux 支持 nlink。
        System.getProperty("os.name").orEmpty().startsWith("Windows")
    } catch (_: IllegalArgumentException) {
        System.getProperty("os.name").orEmpty().startsWith("Windows")
    } catch (_: IOException) { false }

    private fun eligible(rule: StorageRule, path: Path, attrs: BasicFileAttributes, now: Long): Boolean {
        if (rule.cleanup == StorageCleanup.NONE || now - attrs.lastModifiedTime().toMillis() < RETENTION_MS) return false
        val relative = rule.root.relativize(path)
        if (relative.any { it.toString() in setOf("partial", ".git") }) return false
        val name = path.fileName.toString()
        if (name == "lock" || name.endsWith(".lock") || name.endsWith(".part") || name.endsWith(".lck")) return false
        return when (rule.cleanup) {
            StorageCleanup.OLD_LOG -> name.endsWith(".log.gz") || Regex(".*\\.log\\.[0-9]+(?:\\.gz)?").matches(name)
            StorageCleanup.BROWSER_SCREENSHOT -> name.lowercase().endsWith(".png")
            else -> true
        }
    }

    suspend fun quickSafeClean(): AppResult<Long> = clean(pruneDeadProot = true) { it.rule.risk == StorageRiskLevel.SAFE }

    /** 安全清理宿主进程已消失的 PRoot 临时胶水目录。 */
    suspend fun pruneDeadProotTempDirs(): AppResult<Long> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                var freed = 0L
                runtime.value.withStorageCleanup {
                    freed = ProotTempFilesCleaner.prune(pathManager.tmpDir).freedBytes
                }
                plans = emptyMap()
                inspected = false
                freed
            }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = {
                    if (it is CancellationException) throw it
                    AppResult.Failure(AppError(ErrorCode.IO, it.message ?: "清理 PRoot 残留目录失败", it))
                },
            )
        }
    }

    /** 历史 API 名保留：只清理已识别项目缓存，绝不猜测 build/dist/out/target 的用途。 */
    suspend fun cleanProjectBuildArtifacts(projectName: String? = null): AppResult<Long> = clean(requireMatch = projectName != null) { plan ->
        plan.rule.cleanup == StorageCleanup.PROJECT_CACHE && (projectName == null ||
            plan.rule.root.parent == storagePath(pathManager.workspaceDir).resolve(projectName))
    }

    /** 清理全部依赖下载缓存（Gradle / Pip / NPM / Cargo / Go / APT），不含项目缓存与日志。 */
    suspend fun cleanDependencyCaches(): AppResult<Long> = clean(requireMatch = true) { it.rule.cleanup == StorageCleanup.DEPENDENCY }

    suspend fun clearCategory(categoryId: String): AppResult<Unit> = clean(requireMatch = true) { it.rule.category == categoryId }.map { }
    suspend fun clearEntry(categoryId: String, entryId: String): AppResult<Long> {
        val tmpEntryId = "logs:${storagePath(pathManager.tmpDir)}"
        if (categoryId == "logs" && entryId == tmpEntryId) return pruneDeadProotTempDirs()
        return clean(requireMatch = true) { it.rule.category == categoryId && it.rule.id == entryId }
    }
    suspend fun clearCache(): AppResult<Unit> = clearCategory("cache")

    private suspend fun clean(requireMatch: Boolean = false, pruneDeadProot: Boolean = false, select: (Plan) -> Boolean): AppResult<Long> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    check(inspected) { "请先刷新存储占用并查看清理范围" }
                    val selected = plans.values.filter(select)
                    check(!requireMatch || selected.isNotEmpty()) { "此项不可直接清理或已失效，请刷新后重试" }
                    var released = 0L
                    var skipped = 0
                    var failed = 0
                    runtime.value.withStorageCleanup {
                        if (pruneDeadProot) {
                            released += ProotTempFilesCleaner.prune(pathManager.tmpDir).freedBytes
                        }
                        for (plan in selected) for (target in plan.targets) {
                            currentCoroutineContext().ensureActive()
                            try {
                                check(target.path.startsWith(plan.rule.root) && safePath(target.path)) { "路径已改变" }
                                if (!Files.exists(target.path, NOFOLLOW_LINKS)) { skipped++; continue }
                                val attrs = Files.readAttributes(target.path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                                if (!attrs.isRegularFile || attrs.isSymbolicLink || attrs.size() != target.size ||
                                    attrs.lastModifiedTime() != target.modified || attrs.fileKey() != target.key ||
                                    !singleLink(target.path) || !eligible(plan.rule, target.path, attrs, System.currentTimeMillis())) {
                                    skipped++
                                    continue
                                }
                                if (Files.deleteIfExists(target.path)) released += target.size
                            } catch (cancelled: CancellationException) { throw cancelled
                            } catch (_: Exception) { failed++ }
                        }
                    }
                    plans = emptyMap()
                    inspected = false
                    // 部分完成不能伪装成成功，保留明确结果供 UI 呈现。
                    if (failed > 0 || skipped > 0) AppResult.Failure(AppError(ErrorCode.IO,
                        "已删除 $released 字节；跳过 $skipped 个已改变或不存在的文件，失败 $failed 个。请刷新查看剩余占用"))
                    else AppResult.Success(released)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    AppResult.Failure(AppError(ErrorCode.IO, error.message ?: "清理失败", error))
                }
            }
        }

    fun hasEnoughSpace(requiredBytes: Long): Boolean = availableBytes() >= requiredBytes
    private fun availableBytes(): Long = try {
        StatFs(context.filesDir.absolutePath).availableBytes
    } catch (_: Exception) { context.filesDir.usableSpace }
    private fun totalBytes(): Long = try {
        StatFs(context.filesDir.absolutePath).totalBytes
    } catch (_: Exception) { context.filesDir.totalSpace }

    private companion object { const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000 }
}
