package top.wkbin.taixu.harness.skill.importer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import top.wkbin.taixu.core.model.AgentSkill
import top.wkbin.taixu.core.model.skill.AuditLevel
import top.wkbin.taixu.core.model.skill.PromptTemplateBundle
import top.wkbin.taixu.core.model.skill.SecurityAuditReport
import top.wkbin.taixu.core.model.skill.SkillManifest
import top.wkbin.taixu.core.model.skill.SkillPackage
import top.wkbin.taixu.core.tools.skill.SkillPackageInspector

/** 从来源加载的一批候选技能。 */
data class LoadedSkillBatch(
    val origin: SkillOriginMetadata,
    val candidates: List<SkillImportCandidate>,
)

/** 安装到磁盘后的技能结果（调用方再经 `AgentSkillRepository.addCustom` 入库）。 */
data class InstalledSkillResult(
    val skill: AgentSkill,
    val installDir: File,
    val origin: SkillOriginMetadata,
    val dependencies: SkillDependencyReport,
    val replacedExisting: Boolean,
    val renamed: Boolean,
)

/** 上游更新检测结果。 */
sealed interface SkillUpdateCheckResult {
    data object NotTracked : SkillUpdateCheckResult
    data object UpToDate : SkillUpdateCheckResult
    data class UpdateAvailable(
        val candidate: SkillImportCandidate,
        val origin: SkillOriginMetadata,
        val changedLines: List<String>,
        val changedFiles: List<String>,
        val dependencies: SkillDependencyReport,
    ) : SkillUpdateCheckResult
}

/**
 * 多生态技能一键导入、依赖扫描、更新检测与导出门面。
 * 不直接依赖 Room DAO，安装结果返回 [AgentSkill] 交由上层仓储持久化。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class SkillEcosystemImporter(
    private val fetcher: SkillSourceFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val inspector: SkillPackageInspector = SkillPackageInspector(),
) {
    /** 自动识别单行 URL / GitHub 短引用或粘贴的技能正文。 */
    fun load(input: String, kind: String? = null): LoadedSkillBatch {
        val trimmed = input.trim()
        val singleLineLink = trimmed.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
            .singleOrNull()
            ?.takeIf { SkillSourceFetcher.parseGitHubRef(it) != null || it.startsWith("https://") || it.startsWith("http://") }
        val fetched = if (singleLineLink != null) fetcher.fetch(singleLineLink, clock(), kind) else fetcher.fromText(trimmed, clock())
        return LoadedSkillBatch(fetched.origin, SkillEcosystemDiscovery.discover(fetched.tree, fetched.focus))
    }

    fun loadBytes(
        name: String,
        bytes: ByteArray,
        kind: String = SkillOriginMetadata.KIND_FILE,
    ): LoadedSkillBatch {
        val fetched = fetcher.fromBytes(name, bytes, clock(), kind)
        return LoadedSkillBatch(fetched.origin, SkillEcosystemDiscovery.discover(fetched.tree, fetched.focus))
    }

    fun loadFolder(name: String, files: Map<String, ByteArray>): LoadedSkillBatch {
        val fetched = fetcher.fromFolder(name, files, clock())
        return LoadedSkillBatch(fetched.origin, SkillEcosystemDiscovery.discover(fetched.tree, fetched.focus))
    }

    fun scanDependencies(candidate: SkillImportCandidate): SkillDependencyReport =
        SkillDependencyScanner.scan(candidate.markdown, candidate.files, candidate.mcp)

    /** 复用 [SkillPackageInspector] 对候选技能执行离线静态安全审计。 */
    fun auditCandidate(candidate: SkillImportCandidate): SecurityAuditReport = inspector.inspect(
        SkillPackage(
            manifest = SkillManifest(id = candidate.name, name = candidate.name, description = candidate.description),
            templates = PromptTemplateBundle(skillMd = candidate.markdown),
            scripts = candidate.files.keys.filter {
                it.startsWith("scripts/", true) || it.endsWith(".sh") || it.endsWith(".py") || it.endsWith(".js")
            },
            rawFiles = candidate.files,
        ),
    )

    /** 将候选技能经安全审计后原子落盘至 [installRootDir]，更新时复用已有 `skillId`。 */
    fun installCandidate(
        candidate: SkillImportCandidate,
        origin: SkillOriginMetadata,
        installRootDir: File,
        guestRootPrefix: String = "/attachments/skills",
        builtinNames: Set<String> = emptySet(),
        existingSkillId: String? = null,
    ): InstalledSkillResult {
        require(candidate.blocked == null) { "Skill candidate is blocked: ${candidate.blocked}" }
        val audit = auditCandidate(candidate)
        if (audit.level == AuditLevel.BLOCKED) {
            val reason = audit.findings.firstOrNull { it.level == AuditLevel.BLOCKED }?.title ?: "security audit blocked"
            throw SecurityException("Skill blocked by security audit: $reason")
        }
        installRootDir.mkdirs()

        var dirName = candidate.name
        var renamed = false
        if (dirName in builtinNames) {
            dirName = "${dirName.take(55)}-imported"
            renamed = true
        }
        var targetDir = File(installRootDir, dirName)
        var replaced = false
        var existingOrigin: SkillOriginMetadata? = null
        if (targetDir.exists()) {
            existingOrigin = readOrigin(targetDir)
            val sameUpstream = existingOrigin?.url != null &&
                existingOrigin.url == origin.url &&
                existingOrigin.path == candidate.path
            if (sameUpstream) {
                replaced = true
            } else {
                var idx = 2
                while (File(installRootDir, "${dirName.take(60)}-$idx").exists()) idx++
                dirName = "${dirName.take(60)}-$idx"
                targetDir = File(installRootDir, dirName)
                renamed = true
            }
        }

        val resolvedSkillId = existingSkillId ?: (if (replaced) existingOrigin?.skillId else null) ?: "custom_" + UUID.randomUUID().toString().take(8)
        val deps = scanDependencies(candidate)
        val savedOrigin = origin.copy(
            path = candidate.path, treeHash = candidate.treeHash, license = candidate.license,
            adapters = candidate.fixes, displayName = candidate.displayName, manualOnly = candidate.manualOnly,
            mcp = candidate.mcp, importedAt = clock(), dependencies = deps, skillId = resolvedSkillId,
        )

        // 先写入同目录 staging，再原子替换 targetDir，避免中途失败损坏已有技能。
        val stagingDir = File(installRootDir, ".staging-$dirName-${UUID.randomUUID().toString().take(8)}")
        val backupDir = File(installRootDir, ".backup-$dirName-${UUID.randomUUID().toString().take(8)}")
        try {
            stagingDir.mkdirs()
            File(stagingDir, SkillImportCandidate.SKILL_FILE).writeText(candidate.markdown, Charsets.UTF_8)
            candidate.files.forEach { (rel, bytes) ->
                if (!SkillTree.isSafePath(rel) || rel == SkillOriginMetadata.ORIGIN_FILE_NAME) return@forEach
                val dest = File(stagingDir, rel)
                dest.parentFile?.mkdirs()
                dest.writeBytes(bytes)
            }
            File(stagingDir, SkillOriginMetadata.ORIGIN_FILE_NAME).writeText(savedOrigin.encode(), Charsets.UTF_8)
            if (replaced) {
                if (!targetDir.renameTo(backupDir)) throw IOException("Failed to stage existing skill backup")
                if (!stagingDir.renameTo(targetDir)) {
                    backupDir.renameTo(targetDir)
                    throw IOException("Failed to move staged skill into place")
                }
                backupDir.deleteRecursively()
            } else if (!stagingDir.renameTo(targetDir)) {
                throw IOException("Failed to move staged skill into place")
            }
        } finally {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }

        val guestPath = "${guestRootPrefix.trimEnd('/')}/$dirName"
        val promptSuffix = "\n\n【Skill 资源目录】$guestPath\n如需执行该 Skill 附带的脚本，请先检查脚本内容与参数，再从此目录调用。"
        val skill = AgentSkill(
            id = resolvedSkillId,
            name = dirName,
            description = candidate.description.ifBlank { "导入的 Skill" }.take(1024),
            systemPrompt = candidate.markdown + promptSuffix,
            isBuiltin = false,
            category = "自定义",
            resourcePath = targetDir.absolutePath,
        )
        return InstalledSkillResult(skill, targetDir, savedOrigin, deps, replaced, renamed)
    }

    fun readOrigin(installDir: File): SkillOriginMetadata? {
        val file = File(installDir, SkillOriginMetadata.ORIGIN_FILE_NAME)
        if (!file.isFile) return null
        return runCatching { SkillOriginMetadata.decode(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /** 检查已安装技能是否存在上游更新（跟随分支/标签，不钉死在导入 commit）。 */
    fun checkUpdate(installDir: File): SkillUpdateCheckResult {
        val origin = readOrigin(installDir) ?: return SkillUpdateCheckResult.NotTracked
        val url = origin.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: return SkillUpdateCheckResult.NotTracked
        val source = if (origin.kind == SkillOriginMetadata.KIND_GITHUB || SkillSourceFetcher.parseGitHubRef(url) != null) {
            val gh = SkillSourceFetcher.parseGitHubRef(url) ?: return SkillUpdateCheckResult.NotTracked
            "${gh.owner}/${gh.repo}" + (origin.ref?.let { "@$it" } ?: "")
        } else {
            url
        }
        val fetched = fetcher.fetch(source, clock(), origin.kind)
        val discovered = SkillEcosystemDiscovery.discover(fetched.tree, fetched.focus)
        val path = origin.path
        val upstream = if (path == null) {
            discovered.singleOrNull()
        } else {
            discovered.firstOrNull { it.path == path } ?: path.takeIf(String::isNotEmpty)?.let {
                SkillEcosystemDiscovery.discover(fetched.tree, it).firstOrNull { c -> c.path == path }
            }
        } ?: throw IOException("Skill not found upstream: ${origin.label()}")

        val localFiles = readLocalTree(installDir)
        val localHash = SkillTree.hash(localFiles)
        if (upstream.treeHash == origin.treeHash && upstream.treeHash == localHash) {
            return SkillUpdateCheckResult.UpToDate
        }
        val localMd = localFiles[SkillImportCandidate.SKILL_FILE]?.decodeToString().orEmpty()
        val localExtras = localFiles - SkillImportCandidate.SKILL_FILE
        val changedFiles = (upstream.files.keys + localExtras.keys)
            .filter { key -> !(upstream.files[key]?.contentEquals(localExtras[key]) ?: false) }
            .sorted()
        val deps = scanDependencies(upstream)
        return SkillUpdateCheckResult.UpdateAvailable(
            candidate = upstream,
            origin = fetched.origin.copy(kind = origin.kind),
            changedLines = changedLines(localMd, upstream.markdown),
            changedFiles = changedFiles,
            dependencies = deps,
        )
    }

    /** 将本地技能目录导出为标准 `<skillName>/` ZIP（排除 `.taixu-origin.json`）。 */
    fun exportZip(installDir: File, skillName: String = installDir.name): ByteArray {
        val localFiles = readLocalTree(installDir)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            localFiles.toSortedMap().forEach { (rel, bytes) ->
                zos.putNextEntry(ZipEntry("$skillName/$rel"))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun readLocalTree(installDir: File): Map<String, ByteArray> {
        if (!installDir.isDirectory) return emptyMap()
        val rootPath = installDir.toPath()
        val rootCanonical = installDir.canonicalPath
        val out = LinkedHashMap<String, ByteArray>()
        Files.walkFileTree(rootPath, emptySet<FileVisitOption>(), 32, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (Files.isSymbolicLink(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (Files.isSymbolicLink(file) || !attrs.isRegularFile) return FileVisitResult.CONTINUE
                val f = file.toFile()
                if (!f.canonicalPath.startsWith(rootCanonical + File.separator)) return FileVisitResult.CONTINUE
                val rel = rootPath.relativize(file).toString().replace('\\', '/')
                if (rel == SkillOriginMetadata.ORIGIN_FILE_NAME || !SkillTree.isSafePath(rel)) return FileVisitResult.CONTINUE
                out[rel] = f.readBytes()
                return FileVisitResult.CONTINUE
            }
        })
        return out
    }

    companion object {
        fun changedLines(old: String, new: String): List<String> {
            val before = old.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            val after = new.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            return after.filter { it !in before }.map { "+ $it" } + before.filter { it !in after }.map { "- $it" }
        }
    }
}
