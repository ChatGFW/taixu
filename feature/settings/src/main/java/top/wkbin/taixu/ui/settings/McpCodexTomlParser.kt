package top.wkbin.taixu.ui.settings

import java.util.UUID
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.McpTransportType
import top.wkbin.taixu.core.model.validateMcpHttpHeaders

/**
 * 解析 Codex CLI `config.toml` 中的 `[mcp_servers.<name>]` 配置节（净室实现）：
 * 支持 `command`、`args`（单行/多行数组）、`url`、`enabled`、内联表及 `[mcp_servers.<name>.env]` / `.http_headers` 子节。
 * 失败时不回显可能含凭据的原始配置文本。
 */
internal fun parseCodexMcpToml(rawToml: String): Result<List<McpServerConfig>> = runCatching {
    if (rawToml.isBlank()) error("请输入 Codex TOML 内容")

    data class Draft(
        var command: String = "",
        val args: MutableList<String> = mutableListOf(),
        val env: MutableMap<String, String> = linkedMapOf(),
        val headers: MutableMap<String, String> = linkedMapOf(),
        var url: String = "",
        var enabled: Boolean = true,
    )

    val drafts = linkedMapOf<String, Draft>()
    var activeName: String? = null
    var activeSub: String? = null // null | "env" | "http_headers"

    val lines = rawToml.lineSequence().toList()
    var i = 0
    while (i < lines.size) {
        var line = stripTomlComment(lines[i]).trim()
        i++
        if (line.isEmpty()) continue

        if (line.startsWith("[") && line.endsWith("]")) {
            val section = line.substring(1, line.length - 1).trim()
            val (name, sub) = parseMcpSectionHeader(section)
            activeName = name
            activeSub = sub
            if (name != null) drafts.getOrPut(name) { Draft() }
            continue
        }

        val currentName = activeName ?: continue
        val draft = drafts.getOrPut(currentName) { Draft() }
        val eqIdx = findAssignmentEquals(line)
        if (eqIdx <= 0) continue

        val rawKey = unquoteTomlKey(line.substring(0, eqIdx).trim())
        var rawValue = line.substring(eqIdx + 1).trim()

        // 拼接跨行 `[ ... ]` 或 `{ ... }` 值
        while (hasUnbalancedContainer(rawValue) && i < lines.size) {
            rawValue = rawValue + "\n" + stripTomlComment(lines[i]).trim()
            i++
        }

        when (activeSub) {
            "env" -> parseTomlScalarString(rawValue)?.let { draft.env[rawKey] = it }
            "http_headers" -> {
                val hv = parseTomlScalarString(rawValue) ?: error("请求头值必须为字符串")
                draft.headers[rawKey] = hv
            }
            null -> when (rawKey) {
                "command" -> draft.command = parseTomlScalarString(rawValue).orEmpty()
                "url" -> draft.url = parseTomlScalarString(rawValue).orEmpty()
                "enabled" -> draft.enabled = parseTomlBoolean(rawValue)
                "args" -> draft.args += parseTomlStringArray(rawValue)
                "env" -> draft.env.putAll(parseTomlInlineTable(rawValue))
                "http_headers" -> draft.headers.putAll(parseTomlInlineTable(rawValue))
            }
        }
    }

    val configs = drafts.mapNotNull { (name, draft) ->
        val remote = draft.url.isNotBlank()
        if (!remote && draft.command.isBlank()) return@mapNotNull null
        if (draft.headers.isNotEmpty()) validateMcpHttpHeaders(draft.headers)
        McpServerConfig(
            id = "custom_" + UUID.randomUUID(),
            name = name,
            description = if (remote) "Codex HTTP: ${draft.url}" else "Codex Stdio: ${draft.command}",
            transportType = if (remote) McpTransportType.SSE else McpTransportType.STDIO,
            command = draft.command,
            args = draft.args.toList(),
            env = draft.env.toMap(),
            serverUrl = draft.url,
            headers = draft.headers.toMap(),
            isEnabled = draft.enabled,
        )
    }
    require(configs.isNotEmpty()) { "未找到有效的 [mcp_servers.*] 配置" }
    configs
}.recoverCatching {
    error("Codex TOML 格式无效，请检查 [mcp_servers.*] 与请求头字段")
}

private fun parseMcpSectionHeader(section: String): Pair<String?, String?> {
    val parts = splitTomlPath(section)
    if (parts.isEmpty() || parts[0] != "mcp_servers" || parts.size < 2) return null to null
    val name = parts[1]
    val sub = parts.getOrNull(2)
    return if (sub == null || sub == "env" || sub == "http_headers") name to sub else null to null
}

private fun splitTomlPath(raw: String): List<String> {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    var escaped = false
    for (ch in raw) {
        if (escaped) {
            cur.append(ch); escaped = false; continue
        }
        if (quote == '"' && ch == '\\') {
            cur.append(ch); escaped = true; continue
        }
        if (ch == '"' || ch == '\'') {
            quote = when (quote) {
                null -> ch
                ch -> null
                else -> quote
            }
            cur.append(ch)
        } else if (quote == null && ch == '.') {
            out += unquoteTomlKey(cur.toString().trim())
            cur.clear()
        } else {
            cur.append(ch)
        }
    }
    if (cur.isNotEmpty()) out += unquoteTomlKey(cur.toString().trim())
    return out.filter { it.isNotEmpty() }
}

private fun stripTomlComment(line: String): String {
    var quote: Char? = null
    var escaped = false
    for (idx in line.indices) {
        val ch = line[idx]
        if (escaped) {
            escaped = false; continue
        }
        if (quote == '"' && ch == '\\') {
            escaped = true; continue
        }
        if (ch == '"' || ch == '\'') {
            quote = if (quote == null) ch else if (quote == ch) null else quote
        } else if (quote == null && ch == '#') {
            return line.substring(0, idx)
        }
    }
    return line
}

private fun findAssignmentEquals(line: String): Int {
    var quote: Char? = null
    for (idx in line.indices) {
        val ch = line[idx]
        if (ch == '"' || ch == '\'') {
            quote = if (quote == null) ch else if (quote == ch) null else quote
        } else if (quote == null && ch == '=') {
            return idx
        }
    }
    return -1
}

private fun hasUnbalancedContainer(raw: String): Boolean {
    var brackets = 0
    var braces = 0
    var quote: Char? = null
    var escaped = false
    for (ch in raw) {
        if (escaped) {
            escaped = false; continue
        }
        if (quote == '"' && ch == '\\') {
            escaped = true; continue
        }
        if (ch == '"' || ch == '\'') {
            quote = if (quote == null) ch else if (quote == ch) null else quote
        } else if (quote == null) {
            when (ch) {
                '[' -> brackets++
                ']' -> brackets--
                '{' -> braces++
                '}' -> braces--
            }
        }
    }
    return brackets > 0 || braces > 0
}

private fun unquoteTomlKey(key: String): String = parseTomlScalarString(key) ?: key

private fun parseTomlBoolean(raw: String): Boolean = when (raw.trim().lowercase()) {
    "true" -> true
    "false" -> false
    else -> error("Invalid boolean")
}

private fun parseTomlScalarString(raw: String): String? {
    val t = raw.trim()
    if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"')) || (t.startsWith('\'') && t.endsWith('\'')))) {
        val inner = t.substring(1, t.length - 1)
        return if (t.startsWith('"')) unescapeBasicString(inner) else inner
    }
    return null
}

private fun unescapeBasicString(raw: String): String {
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        if (ch == '\\' && i + 1 < raw.length) {
            i++
            sb.append(
                when (raw[i]) {
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    '\\' -> '\\'
                    '"' -> '"'
                    else -> raw[i]
                },
            )
        } else {
            sb.append(ch)
        }
        i++
    }
    return sb.toString()
}

private fun parseTomlStringArray(raw: String): List<String> {
    val t = raw.trim()
    require(t.startsWith('[') && t.endsWith(']')) { "Expected TOML array" }
    val inner = t.substring(1, t.length - 1).trim()
    if (inner.isEmpty()) return emptyList()
    return splitTopLevelComma(inner)
        .filter { it.isNotBlank() }
        .map { item -> parseTomlScalarString(item) ?: error("Array element must be string") }
}

private fun parseTomlInlineTable(raw: String): Map<String, String> {
    val t = raw.trim()
    require(t.startsWith('{') && t.endsWith('}')) { "Expected TOML inline table" }
    val inner = t.substring(1, t.length - 1).trim()
    if (inner.isEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    for (entry in splitTopLevelComma(inner)) {
        if (entry.isBlank()) continue
        val eq = findAssignmentEquals(entry)
        require(eq > 0) { "Invalid inline table entry" }
        val key = unquoteTomlKey(entry.substring(0, eq).trim())
        val value = parseTomlScalarString(entry.substring(eq + 1).trim()) ?: error("Inline table values must be strings")
        result[key] = value
    }
    return result
}

private fun splitTopLevelComma(raw: String): List<String> {
    val result = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    var escaped = false
    for (ch in raw) {
        if (escaped) {
            cur.append(ch); escaped = false; continue
        }
        if (quote == '"' && ch == '\\') {
            cur.append(ch); escaped = true; continue
        }
        if (ch == '"' || ch == '\'') {
            quote = if (quote == null) ch else if (quote == ch) null else quote
            cur.append(ch)
        } else if (quote == null && ch == ',') {
            result += cur.toString().trim()
            cur.clear()
        } else {
            cur.append(ch)
        }
    }
    if (cur.isNotEmpty()) result += cur.toString().trim()
    return result
}
