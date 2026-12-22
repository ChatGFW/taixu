package top.wkbin.taixu.harness.skill.importer

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 技能文件树安全校验与确定性指纹工具。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object SkillTree {
    /** 单份技能最大字节数（10 MiB）。 */
    const val MAX_BYTES: Long = 10L shl 20
    const val MAX_FILES: Int = 1000

    /** 按相对路径排序依次将路径、长度、字节内容送入 SHA-256，生成整树指纹。 */
    fun hash(files: Map<String, ByteArray>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((rel, bytes) in files.toSortedMap()) {
            md.update(rel.toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
            md.update(0)
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 路径安全校验：相对路径、无 `..`/`.`/空段、无反斜杠或 NUL、不进入 `.git/`。 */
    fun isSafePath(rel: String): Boolean =
        rel.isNotEmpty() &&
            !rel.startsWith("/") &&
            '\\' !in rel &&
            '\u0000' !in rel &&
            rel.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
            !rel.startsWith(".git/")
}

/** 技能目录内单个可执行脚本及其检测出的依赖列表。 */
@Serializable
data class SkillScriptEntry(
    val file: String,
    val interpreter: String,
    val needs: List<String> = emptyList(),
)

/** 技能沙箱依赖扫描结果。 */
@Serializable
data class SkillDependencyReport(
    val scripts: List<SkillScriptEntry> = emptyList(),
    val systemPackages: List<String> = emptyList(),
    val pythonPackages: List<String> = emptyList(),
    val npmPackages: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = scripts.isEmpty() &&
            systemPackages.isEmpty() &&
            pythonPackages.isEmpty() &&
            npmPackages.isEmpty() &&
            mcpServers.isEmpty()
}

/**
 * 导入技能的来源元数据，落盘于技能目录下的 [.taixu-origin.json]，
 * 供来源展示、依赖审计与上游更新检测复用。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
@Serializable
data class SkillOriginMetadata(
    val kind: String,
    val url: String? = null,
    val ref: String? = null,
    val commit: String? = null,
    val path: String? = null,
    val importedAt: Long = 0L,
    val treeHash: String? = null,
    val license: String? = null,
    val adapters: List<String> = emptyList(),
    val displayName: String? = null,
    val manualOnly: Boolean = false,
    val mcp: List<String> = emptyList(),
    val dependencies: SkillDependencyReport = SkillDependencyReport(),
    val skillId: String? = null,
) {
    /** 便于界面展示的单行来源描述（如 `github.com/org/repo · skills/pdf`）。 */
    fun label(): String {
        val where = url
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?.removeSuffix(".git")
            ?.trimEnd('/')
            ?: kind
        return listOfNotNull(where, path?.takeIf { it.isNotEmpty() }).joinToString(" · ")
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val KIND_GITHUB = "github"
        const val KIND_URL = "url"
        const val KIND_FILE = "file"
        const val KIND_FOLDER = "folder"
        const val KIND_PASTE = "paste"
        const val ORIGIN_FILE_NAME = ".taixu-origin.json"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            prettyPrint = true
        }

        fun decode(text: String): SkillOriginMetadata? =
            runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}

/** 从来源文件树发现的一份候选技能（预览与安装共用）。 */
data class SkillImportCandidate(
    val name: String,
    val originalName: String?,
    val path: String,
    val markdown: String,
    val description: String,
    val files: Map<String, ByteArray>,
    val fixes: List<String>,
    val warnings: List<String>,
    val standard: Boolean,
    val blocked: String? = null,
    val displayName: String? = null,
    val manualOnly: Boolean = false,
    val license: String? = null,
    val mcp: List<String> = emptyList(),
) {
    val totalBytes: Long
        get() = markdown.toByteArray(Charsets.UTF_8).size.toLong() + files.values.sumOf { it.size.toLong() }

    val treeHash: String
        get() = SkillTree.hash(files + (SKILL_FILE to markdown.toByteArray(Charsets.UTF_8)))

    companion object {
        const val SKILL_FILE = "SKILL.md"
    }
}
