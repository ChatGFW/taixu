package top.wkbin.taixu.runtime.provider

import java.io.File

/**
 * `TaiXuDocumentsProvider` 的纯 Kotlin 路径映射与沙箱逃逸守卫（对齐 Twoyi 0.7.5 `TwoyiDocumentsProvider`）：
 * - 虚拟根 `root` 下仅暴露三个明确受控的子域：
 *   1. `workspace` → `filesDir/linux-runtime/workspace`（允许读写/新建/重命名/删除）
 *   2. `trajectories` → `filesDir/phone-trajectories`（只读：分身每步 JSONL 轨迹与耗时诊断）
 *   3. `logs` → `filesDir/linux-runtime/logs`（只读：运行时日志）
 * - 严禁暴露 `noBackupFilesDir`（含加密凭据）、Room 数据库、`distros` 与 `attachments/sessions`；
 * - 所有读写均核验 `canonicalFile` 严格落在对应挂载根之内，阻断 `..` 与符号链接越界。
 */
internal class TaiXuDocumentPaths(private val appFilesDir: File) {

    data class MountDomain(
        val key: String,
        val title: String,
        val dir: File,
        val writable: Boolean,
    )

    sealed interface ResolvedDoc {
        data object VirtualRoot : ResolvedDoc
        data class Entry(
            val documentId: String,
            val domain: MountDomain,
            val file: File,
            val isDomainRoot: Boolean,
        ) : ResolvedDoc
    }

    private val baseDomains: List<MountDomain> = listOf(
        MountDomain(
            key = DOMAIN_WORKSPACE,
            title = "workspace",
            dir = File(appFilesDir, "linux-runtime/workspace"),
            writable = true,
        ),
        MountDomain(
            key = DOMAIN_TRAJECTORIES,
            title = "trajectories",
            dir = File(appFilesDir, "phone-trajectories"),
            writable = false,
        ),
        MountDomain(
            key = DOMAIN_LOGS,
            title = "logs",
            dir = File(appFilesDir, "linux-runtime/logs"),
            writable = false,
        ),
    )

    val domains: List<MountDomain>
        get() {
            val maintDistro = RootfsMaintenanceState.activeDistroId(appFilesDir) ?: return baseDomains
            val rootfsDir = File(appFilesDir, "linux-runtime/distros/$maintDistro/rootfs")
            if (!rootfsDir.isDirectory) return baseDomains
            return baseDomains + MountDomain(
                key = DOMAIN_ROOTFS,
                title = "rootfs ($maintDistro · 维护模式)",
                dir = rootfsDir,
                writable = true,
            )
        }

    fun resolve(documentId: String): ResolvedDoc {
        val clean = documentId.trim()
        if (clean.isEmpty() || clean == ROOT_DOC_ID) return ResolvedDoc.VirtualRoot
        require('\u0000' !in clean) { "Invalid documentId" }

        val domainKey = clean.substringBefore('/')
        val relative = clean.substringAfter('/', missingDelimiterValue = "")
        val domain = domains.firstOrNull { it.key == domainKey }
            ?: if (domainKey == DOMAIN_ROOTFS) {
                throw SecurityException("RootFS 维护模式已关闭，请先在开发者 → 运行时自愈中开启")
            } else {
                throw SecurityException("未授权的文档域：$domainKey")
            }
        domain.dir.mkdirs()
        val domainCanonical = domain.dir.canonicalFile

        if (relative.isEmpty()) {
            return ResolvedDoc.Entry(
                documentId = domain.key,
                domain = domain,
                file = domainCanonical,
                isDomainRoot = true,
            )
        }

        val segments = relative.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw SecurityException("拒绝越界相对路径：$clean")
        }
        val target = File(domainCanonical, segments.joinToString(File.separator))
        val targetCanonical = target.canonicalFile
        ensureInside(domainCanonical, targetCanonical)
        val normalizedRel = targetCanonical.relativeTo(domainCanonical).invariantSeparatorsPath
        return ResolvedDoc.Entry(
            documentId = "${domain.key}/$normalizedRel",
            domain = domain,
            file = targetCanonical,
            isDomainRoot = false,
        )
    }

    fun documentIdFor(domain: MountDomain, file: File): String {
        val domainCanonical = domain.dir.canonicalFile
        val targetCanonical = file.canonicalFile
        ensureInside(domainCanonical, targetCanonical)
        val rel = targetCanonical.relativeTo(domainCanonical).invariantSeparatorsPath
        return if (rel.isEmpty()) domain.key else "${domain.key}/$rel"
    }

    fun isChildDocument(parentDocumentId: String, childDocumentId: String): Boolean {
        val parent = resolve(parentDocumentId)
        val child = resolve(childDocumentId)
        return when (parent) {
            ResolvedDoc.VirtualRoot -> true
            is ResolvedDoc.Entry -> when (child) {
                ResolvedDoc.VirtualRoot -> false
                is ResolvedDoc.Entry -> parent.domain.key == child.domain.key && (
                    child.documentId == parent.documentId ||
                        child.documentId.startsWith(parent.documentId + "/")
                    )
            }
        }
    }

    fun sanitizeChildName(displayName: String): String {
        val trimmed = displayName.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 255) { "文件名长度不合法" }
        require('/' !in trimmed && '\\' !in trimmed && '\u0000' !in trimmed) { "文件名包含非法路径分隔符" }
        require(trimmed != "." && trimmed != "..") { "非法文件名：$trimmed" }
        return trimmed
    }

    private fun ensureInside(domainCanonical: File, candidateCanonical: File) {
        val rootPath = domainCanonical.path
        val candidatePath = candidateCanonical.path
        val inside = candidatePath == rootPath || candidatePath.startsWith(rootPath + File.separator)
        if (!inside) {
            throw SecurityException("拒绝符号链接或目录穿越访问")
        }
    }

    companion object {
        const val ROOT_ID = "taixu_root"
        const val ROOT_DOC_ID = "root"
        const val DOMAIN_WORKSPACE = "workspace"
        const val DOMAIN_TRAJECTORIES = "trajectories"
        const val DOMAIN_LOGS = "logs"
        const val DOMAIN_ROOTFS = "rootfs"
    }
}
