package top.wkbin.taixu.harness.skill.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 多生态技能发现器：按优先级从文件树中识别技能并适配为统一 [SkillImportCandidate]。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * 发现顺序：
 * 1. `.claude-plugin/marketplace.json` / `plugin.json` 声明的本地目录；
 * 2. 根目录 `SKILL.md`；
 * 3. 约定目录（`skills/`、`.claude/skills/`、`.agents/skills/` 等）最多 3 层，浅层遮蔽深层；
 * 4. 全树递归 `SKILL.md`（跳过 `node_modules` / `.git` / 构建目录等）；
 * 5. 非标准回退：Cursor `.mdc`、Claude commands/agents、带头部 md、`CLAUDE.md`/`AGENTS.md`/`GEMINI.md`、`README.md`、单 md。
 */
object SkillEcosystemDiscovery {
    private val CONVENTIONAL_ROOTS = listOf(
        "skills", "skills/.curated", "skills/.experimental", "skills/.system",
        ".claude/skills", ".agents/skills", ".codex/skills", ".github/skills",
        ".cursor/skills", ".opencode/skills", ".gemini/skills", ".windsurf/skills",
        ".roo/skills", ".cline/skills", ".goose/skills", ".kiro/skills",
        ".trae/skills", ".qwen/skills", ".continue/skills", ".augment/skills",
        ".amp/skills", "agent-skills", "claude-skills", "plugins",
        "src/skills", "public/skills", "examples/skills", "document-skills",
    )
    private val SKIP_DIRS = setOf(
        "node_modules", ".git", "__pycache__", ".venv", "venv",
        "dist", "build", "target", "test-fixtures", "fixtures", "__tests__",
    )
    private val IGNORED_NON_STANDARD = setOf(
        "readme.md", "license.md", "changelog.md", "contributing.md",
        "code_of_conduct.md", "security.md", "claude.md", "agents.md", "gemini.md",
    )
    private val INSTRUCTION_FILES = setOf("claude.md", "agents.md", "gemini.md")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 在 [tree] 中发现候选技能；若 [focus] 非空，则仅在其指定的文件或子树内查找。 */
    fun discover(tree: Map<String, ByteArray>, focus: String = ""): List<SkillImportCandidate> {
        val all = tree.filterKeys(SkillTree::isSafePath)
        val f = focus.trim('/')
        if (f.isNotEmpty() && f in all) {
            val dir = f.substringBeforeLast('/', "")
            val isSkillFile = f.substringAfterLast('/').equals(SkillImportCandidate.SKILL_FILE, ignoreCase = true)
            val targetDir = if (isSkillFile) dir else f
            return listOf(build(all, targetDir, f, standard = isSkillFile, taken = emptySet()))
        }
        val scoped = if (f.isEmpty()) {
            all
        } else {
            all.filterKeys { it.startsWith("$f/") }.mapKeys { it.key.removePrefix("$f/") }
        }
        val dirs = declared(scoped) ?: rootSkill(scoped) ?: conventional(scoped) ?: recursive(scoped)
        val candidates = if (dirs.isNotEmpty()) {
            val taken = dirs.toSet()
            dirs.mapNotNull { dir ->
                val file = skillFileIn(scoped, dir) ?: return@mapNotNull null
                build(scoped, dir, file, standard = true, taken = taken, rootName = f.substringAfterLast('/'))
            }
        } else {
            nonStandard(scoped)
        }
        val prefix = if (f.isEmpty()) "" else "$f/"
        return deduplicateNames(candidates.map { it.copy(path = (prefix + it.path).trimEnd('/')) })
    }

    /** 小写字母、数字与连字符，最长 64 字符。不含 ASCII 字母数字时返回空串。 */
    fun normalizeName(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(64).trim('-')

    private fun deduplicateNames(list: List<SkillImportCandidate>): List<SkillImportCandidate> {
        val seen = HashMap<String, Int>()
        return list.map { candidate ->
            val count = seen.merge(candidate.name, 1, Int::plus) ?: 1
            if (count == 1) candidate
            else candidate.copy(name = "${candidate.name.take(60)}-$count", fixes = candidate.fixes + "name_deduplicated")
        }
    }

    private fun skillFileIn(tree: Map<String, ByteArray>, dir: String): String? {
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        return tree.keys.firstOrNull {
            it.startsWith(prefix) && it.removePrefix(prefix).equals(SkillImportCandidate.SKILL_FILE, ignoreCase = true)
        }
    }

    private fun hasSkill(tree: Map<String, ByteArray>, dir: String): Boolean = skillFileIn(tree, dir) != null

    private fun declared(tree: Map<String, ByteArray>): List<String>? {
        val dirs = linkedSetOf<String>()
        fun norm(p: String) = p.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
        fun addSkillsOf(root: String, skills: JsonElement?) {
            val base = norm(root)
            val listed = when (skills) {
                is JsonPrimitive -> listOfNotNull(skills.contentOrNull)
                is JsonArray -> skills.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                else -> emptyList()
            }
            val roots = listed.ifEmpty { listOf("skills") }.map { item ->
                listOf(base, norm(item)).filter { it.isNotEmpty() }.joinToString("/")
            }
            for (r in roots) {
                if (hasSkill(tree, r)) dirs += r else dirs += within(tree, r, 2)
            }
        }
        tree[".claude-plugin/marketplace.json"]?.let { bytes ->
            val doc = runCatching { json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            (doc?.get("plugins") as? JsonArray)?.forEach { entry ->
                val obj = entry as? JsonObject ?: return@forEach
                val src = when (val s = obj["source"]) {
                    is JsonPrimitive -> s.contentOrNull
                    is JsonObject -> (s["path"] as? JsonPrimitive)?.contentOrNull
                    else -> null
                } ?: ""
                if (src.startsWith("http") || src.contains("github.com")) return@forEach
                addSkillsOf(src, obj["skills"])
            }
        }
        tree[".claude-plugin/plugin.json"]?.let { bytes ->
            val doc = runCatching { json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            addSkillsOf("", doc?.get("skills"))
        }
        return dirs.filter { hasSkill(tree, it) }.takeIf { it.isNotEmpty() }
    }

    private fun rootSkill(tree: Map<String, ByteArray>): List<String>? =
        if (hasSkill(tree, "")) listOf("") else null

    private fun conventional(tree: Map<String, ByteArray>): List<String>? =
        CONVENTIONAL_ROOTS.flatMap { within(tree, it, 3) }.distinct().let(::shadow).takeIf { it.isNotEmpty() }

    private fun recursive(tree: Map<String, ByteArray>): List<String> =
        tree.keys
            .filter { it.substringAfterLast('/').equals(SkillImportCandidate.SKILL_FILE, ignoreCase = true) }
            .map { it.substringBeforeLast('/', "") }
            .filter { dir -> dir.split('/').none { it in SKIP_DIRS } }
            .let(::shadow)

    private fun within(tree: Map<String, ByteArray>, root: String, depth: Int): List<String> {
        val prefix = if (root.isEmpty()) "" else "$root/"
        return tree.keys
            .filter { it.startsWith(prefix) && it.substringAfterLast('/').equals(SkillImportCandidate.SKILL_FILE, ignoreCase = true) }
            .map { it.substringBeforeLast('/', "") }
            .filter { dir ->
                dir != root &&
                    dir.removePrefix(prefix).split('/').size <= depth &&
                    dir.split('/').none { it in SKIP_DIRS }
            }
            .let(::shadow)
    }

    private fun shadow(dirs: List<String>): List<String> =
        dirs.sortedBy { it.count { c -> c == '/' } }.fold(mutableListOf()) { acc, dir ->
            if (acc.none { ancestor -> ancestor.isEmpty() || dir.startsWith("$ancestor/") }) acc += dir
            acc
        }

    private fun nonStandard(tree: Map<String, ByteArray>): List<SkillImportCandidate> {
        val inAllowedDir = tree.keys.filter { k -> k.split('/').dropLast(1).none { it in SKIP_DIRS } }
        val cursorRules = inAllowedDir.filter { it.lowercase().endsWith(".mdc") }
        val claudeSpecials = inAllowedDir.filter { k ->
            val lower = "/${k.lowercase()}"
            k.lowercase().endsWith(".md") && ("/commands/" in lower || "/agents/" in lower)
        }
        val genericMds = inAllowedDir.filter { k ->
            val name = k.substringAfterLast('/').lowercase()
            (name.endsWith(".md") || name.endsWith(".markdown")) && name !in IGNORED_NON_STANDARD
        }
        val withHeader = genericMds.filter { k ->
            val parsed = parseFrontmatter(tree[k]!!.decodeToString())
            parsed.hadHeader && (parsed.fields.containsKey("description") || parsed.fields.containsKey("name"))
        }
        val picked = (cursorRules + claudeSpecials + withHeader).distinct().ifEmpty {
            val instructions = inAllowedDir.filter { it.substringAfterLast('/').lowercase() in INSTRUCTION_FILES }
            instructions.ifEmpty {
                val readme = inAllowedDir
                    .filter { it.substringAfterLast('/').equals("README.md", ignoreCase = true) }
                    .minByOrNull { it.count { c -> c == '/' } }
                listOfNotNull(readme ?: genericMds.singleOrNull())
            }
        }
        return picked.map { file -> build(tree, file, file, standard = false, taken = emptySet()) }
    }

    private fun build(
        tree: Map<String, ByteArray>,
        dir: String,
        file: String,
        standard: Boolean,
        taken: Set<String>,
        rootName: String = "",
    ): SkillImportCandidate {
        val fixes = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val single = dir == file
        val rawText = tree[file]!!.decodeToString().removePrefix("\uFEFF")
        if (rawText.contains('\r')) fixes += "line_endings"
        val markdown = rawText.replace("\r\n", "\n").replace('\r', '\n')
        val parsed = parseFrontmatter(markdown)
        val fields = parsed.fields
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        val others = taken.filter { it != dir && (dir.isEmpty() || it.startsWith(prefix)) }
        val files = if (single) {
            emptyMap()
        } else {
            tree.filterKeys { k -> k.startsWith(prefix) && k != file && others.none { o -> k.startsWith("$o/") } }
                .mapKeys { it.key.removePrefix(prefix) }
        }
        if (!single && file.substringAfterLast('/') != SkillImportCandidate.SKILL_FILE) fixes += "skill_file_renamed"

        val base = if (single) {
            file.substringAfterLast('/').substringBeforeLast('.')
        } else {
            dir.ifEmpty { rootName }.substringAfterLast('/')
        }
        val originalName = fields["name"]?.takeIf { it.isNotBlank() }
        val fromName = originalName?.let(::normalizeName)?.takeIf { it.isNotEmpty() }
        val name = fromName
            ?: normalizeName(base).takeIf { it.isNotEmpty() && !it.equals("readme", ignoreCase = true) }
            ?: "skill-" + SkillTree.hash(mapOf("" to markdown.toByteArray(Charsets.UTF_8))).take(8)
        when {
            originalName == null || fromName == null -> fixes += "name_from_path"
            fromName != originalName -> fixes += "name_normalized"
        }
        if (!parsed.hadHeader) fixes += "no_header"
        val descBase = fields["description"] ?: fields["summary"] ?: fields["desc"]
        if (fields["description"] == null && descBase != null) fixes += "field_alias"
        val whenToUse = fields["when_to_use"] ?: fields["when-to-use"]
        val description = buildString {
            append(descBase?.takeIf { it.isNotBlank() } ?: firstSummaryLine(parsed.body))
            if (!whenToUse.isNullOrBlank()) {
                if (isNotEmpty()) append(' ')
                append(whenToUse)
                fixes += "when_to_use_joined"
            }
        }
        if (descBase == null) fixes += "description_from_body"
        val codex = files["agents/openai.yaml"]?.decodeToString()?.let(::parseCodexYaml)
        if (codex != null) fixes += "codex_metadata"
        val displayName = fields["title"] ?: fields["display_name"] ?: fields["displayname"] ?: codex?.displayName
        if (fields["title"] != null || fields["display_name"] != null || fields["displayname"] != null) fixes += "field_alias"

        sourceKind(file, single)?.let { fixes += it }
        val mcp = (parseList(fields["mcp"] ?: fields["mcp_servers"]) + codex?.mcp.orEmpty()).distinct()
        val manualOnly = fields["disable-model-invocation"]?.equals("true", ignoreCase = true) == true ||
            codex?.manualOnly == true
        if (description.length > 1024) warnings += "description_long"
        if (parsed.body.lines().size > 500) warnings += "body_long"
        if (mcp.isNotEmpty()) warnings += "needs_mcp"

        val bytes = markdown.toByteArray(Charsets.UTF_8).size.toLong() + files.values.sumOf { it.size.toLong() }
        val blocked = when {
            parsed.body.isBlank() && description.isBlank() -> "empty"
            bytes > SkillTree.MAX_BYTES -> "too_large"
            files.size + 1 > SkillTree.MAX_FILES -> "too_many_files"
            else -> null
        }
        return SkillImportCandidate(
            name = name,
            originalName = originalName,
            path = if (single) file else dir,
            markdown = markdown,
            description = description,
            files = files,
            fixes = fixes.distinct(),
            warnings = warnings.distinct(),
            standard = standard,
            blocked = blocked,
            displayName = displayName?.takeIf { it.isNotBlank() },
            manualOnly = manualOnly,
            license = fields["license"]?.takeIf { it.isNotBlank() },
            mcp = mcp,
        )
    }

    private fun sourceKind(file: String, single: Boolean): String? {
        if (!single) return null
        val lower = file.lowercase()
        val base = lower.substringAfterLast('/')
        return when {
            lower.endsWith(".mdc") -> "cursor_rule"
            "/commands/" in "/$lower" -> "claude_command"
            "/agents/" in "/$lower" -> "claude_agent"
            base == "claude.md" -> "claude_md"
            base == "agents.md" -> "agents_md"
            base == "gemini.md" -> "gemini_md"
            base == "readme.md" -> "readme_main"
            base == "skill.md" -> null
            else -> "single_markdown"
        }
    }

    private fun firstSummaryLine(body: String): String =
        body.lineSequence()
            .map { it.trim().removePrefix("#").trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            ?.take(240)
            .orEmpty()

    private fun parseList(raw: String?): List<String> =
        raw?.trim()?.trim('[', ']')?.split(',')?.map { it.trim().trim('"', '\'') }?.filter { it.isNotEmpty() }.orEmpty()

    private data class ParsedFrontmatter(val hadHeader: Boolean, val fields: Map<String, String>, val body: String)

    private fun parseFrontmatter(markdown: String): ParsedFrontmatter {
        if (!markdown.startsWith("---")) return ParsedFrontmatter(false, emptyMap(), markdown)
        val lines = markdown.lines()
        val endIdx = lines.drop(1).indexOfFirst { it.trim() == "---" || it.trim() == "..." }
        if (endIdx < 0) return ParsedFrontmatter(false, emptyMap(), markdown)
        val headerLines = lines.subList(1, endIdx + 1)
        val fields = LinkedHashMap<String, String>()
        var i = 0
        while (i < headerLines.size) {
            val trimmed = headerLines[i].trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || ':' !in trimmed) {
                i++
                continue
            }
            val key = trimmed.substringBefore(':').trim().lowercase()
            var value = trimmed.substringAfter(':').trim()
            i++
            if (value == ">" || value == "|-" || value == ">-" || value == "|") {
                val sb = StringBuilder()
                while (i < headerLines.size && (headerLines[i].startsWith(" ") || headerLines[i].startsWith("\t") || headerLines[i].isBlank())) {
                    if (headerLines[i].isNotBlank()) sb.append(' ').append(headerLines[i].trim())
                    i++
                }
                value = sb.toString().trim()
            } else {
                value = value.trim('"', '\'')
            }
            if (key.isNotEmpty() && value.isNotEmpty()) fields[key] = value
        }
        val body = lines.drop(endIdx + 2).joinToString("\n").trim()
        return ParsedFrontmatter(true, fields, body)
    }

    private data class CodexMetadata(val displayName: String?, val manualOnly: Boolean, val mcp: List<String>)

    private fun parseCodexYaml(text: String): CodexMetadata {
        var displayName: String? = null
        var manualOnly = false
        val mcp = mutableListOf<String>()
        var section = ""
        var sawMcpType = false
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (indent == 0 && trimmed.endsWith(":")) {
                section = trimmed.removeSuffix(":").trim().lowercase()
                sawMcpType = false
                continue
            }
            val key = trimmed.removePrefix("- ").substringBefore(':').trim().lowercase()
            val value = trimmed.substringAfter(':', "").trim().trim('"', '\'')
            when (section) {
                "interface" -> if (key == "display_name" && value.isNotEmpty()) displayName = value
                "policy" -> if (key == "allow_implicit_invocation" && value.equals("false", true)) manualOnly = true
                "dependencies" -> {
                    if (key == "type") sawMcpType = value.equals("mcp", ignoreCase = true)
                    else if (sawMcpType && (key == "value" || key == "name") && value.isNotEmpty()) {
                        mcp += value
                        sawMcpType = false
                    }
                }
            }
        }
        return CodexMetadata(displayName, manualOnly, mcp.distinct())
    }
}
