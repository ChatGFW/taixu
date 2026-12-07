package top.wkbin.taixu.harness.workflow

import top.wkbin.taixu.core.common.shell.ShellQuote

private val ANDROID_SERVICE_NAME = Regex("^[A-Za-z0-9_.\\-]+$")
private val FORBIDDEN_SHELL_META = setOf(';', '&', '|', '`', '$', '(', ')', '<', '>', '\n', '\r', '\u0000')

internal fun sanitizeAndroidUserId(raw: String): String {
    val trimmed = raw.trim().ifEmpty { "0" }
    return when {
        trimmed.equals("current", ignoreCase = true) -> "current"
        trimmed.equals("all", ignoreCase = true) -> "all"
        trimmed.toIntOrNull()?.let { it >= 0 } == true -> trimmed
        else -> throw IllegalArgumentException("user 参数不合法：$raw")
    }
}

internal fun buildSafeAndroidCmd(service: String, args: String): String {
    val cleanService = service.trim()
    require(ANDROID_SERVICE_NAME.matches(cleanService)) { "cmd.service 名称不合法：$service" }
    val cleanArgs = args.trim()
    if (cleanArgs.isEmpty()) return "/system/bin/cmd ${ShellQuote.of(cleanService)}"
    require(cleanArgs.none { it in FORBIDDEN_SHELL_META }) { "cmd.args 包含禁止的 Shell 元字符" }
    val tokens = tokenizeSimpleArgs(cleanArgs)
    if (tokens.isEmpty()) return "/system/bin/cmd ${ShellQuote.of(cleanService)}"
    return "/system/bin/cmd ${ShellQuote.of(cleanService)} " + tokens.joinToString(" ") { ShellQuote.of(it) }
}

private fun tokenizeSimpleArgs(input: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    for (ch in input) {
        when {
            quote != null -> if (ch == quote) quote = null else current.append(ch)
            ch == '\'' || ch == '"' -> quote = ch
            ch.isWhitespace() -> if (current.isNotEmpty()) {
                tokens += current.toString()
                current.clear()
            }
            else -> current.append(ch)
        }
    }
    require(quote == null) { "cmd.args 引号未闭合" }
    if (current.isNotEmpty()) tokens += current.toString()
    return tokens
}
