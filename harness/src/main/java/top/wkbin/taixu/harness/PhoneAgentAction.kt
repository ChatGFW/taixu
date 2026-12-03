package top.wkbin.taixu.harness

import top.wkbin.taixu.core.datastore.GuiSecretMeta

/**
 * AutoGLM / Mobilerun 一类手机操作模型的动作。
 * 支持 `0..1000` 归一化坐标（`element=[x, y]`）与无障碍控件索引（`index=N`）双模定位。
 */
internal sealed class PhoneAgentAction {
    data class Tap(val x: Int, val y: Int, val index: Int? = null) : PhoneAgentAction()
    data class DoubleTap(val x: Int, val y: Int, val index: Int? = null) : PhoneAgentAction()
    data class LongPress(val x: Int, val y: Int, val index: Int? = null) : PhoneAgentAction()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : PhoneAgentAction()
    data class Type(val text: String, val index: Int? = null) : PhoneAgentAction()
    data class TypeSecret(val secretId: String, val index: Int? = null) : PhoneAgentAction()
    data class Launch(val app: String) : PhoneAgentAction()
    data class Finish(val message: String) : PhoneAgentAction()
    data class TakeOver(val message: String, val confirm: Boolean = false) : PhoneAgentAction()
    data class Note(val message: String) : PhoneAgentAction()
    data object Back : PhoneAgentAction()
    data object Home : PhoneAgentAction()
    data class Wait(val durationMs: Long = 1000L) : PhoneAgentAction()
}

/** 只解析单条正式回答，不执行 think 或字符串正文里的指令，多条动作一律拒绝（保持单动作调用方兼容）。 */
internal fun parsePhoneAgentAction(raw: String): PhoneAgentAction? {
    val body = extractAnswerBody(raw) ?: return null
    val calls = scanPhoneActionCalls(body) ?: return null
    return calls.singleOrNull()
}

internal fun extractAnswerBody(raw: String): String? {
    if (raw.length > 32_768) return null
    val answers = Regex("<answer>([\\s\\S]*?)</answer>").findAll(raw).toList()
    if (answers.size > 1) return null
    if (answers.isEmpty() && (raw.contains("<answer>") || raw.contains("</answer>"))) return null
    val strippedMemory = raw.replace(Regex("<add_memory>[\\s\\S]*?</add_memory>"), "")
    val source = answers.singleOrNull()?.groupValues?.get(1)
        ?: strippedMemory.replace(Regex("<think>[\\s\\S]*?</think>"), "")
    if (answers.isEmpty() && (source.contains("<think>") || source.contains("</think>"))) return null
    if (source.contains("<add_memory>") || source.contains("</add_memory>")) return null
    return source
}

internal fun scanPhoneActionCalls(source: String): List<PhoneAgentAction>? {
    val startMatch = Regex("(?m)^\\s*(do|finish)\\s*\\(").find(source) ?: return null
    var cursor = startMatch.range.first
    val actions = ArrayList<PhoneAgentAction>(3)
    while (cursor < source.length) {
        while (cursor < source.length && source[cursor].isWhitespace()) cursor++
        if (cursor >= source.length) break
        if (source.substring(cursor).trim() == "```") break
        val head = Regex("^(do|finish)\\s*\\(").find(source.substring(cursor)) ?: return null
        val fnName = head.groupValues[1]
        val argsStart = cursor + head.range.last + 1
        val scanner = PhoneActionArguments(source, argsStart)
        val fields = scanner.read() ?: return null
        val parsed = buildPhoneAction(fnName, fields) ?: return null
        actions += parsed
        cursor = scanner.nextOffset()
        while (cursor < source.length && source[cursor].isWhitespace()) {
            cursor++
        }
    }
    return actions.takeIf { it.isNotEmpty() }
}

private fun buildPhoneAction(fnName: String, fields: Map<String, PhoneArgument>): PhoneAgentAction? {
    fun point(key: String) = fields[key]?.point()
    fun text(key: String) = fields[key]?.string()
    fun index(key: String) = fields[key]?.indexInt()

    if (fnName == "finish") {
        if (fields.keys.any { it != "message" }) return null
        return text("message")?.let { PhoneAgentAction.Finish(it.ifBlank { "已完成" }) }
    }
    val action = text("action")?.trim()?.lowercase() ?: return null
    val allowed = when (action) {
        "tap", "click", "double tap", "double_tap", "long press", "long_press" -> setOf("action", "element", "index", "message")
        "swipe" -> setOf("action", "start", "end")
        "type", "type_name" -> setOf("action", "text", "index")
        "type_secret", "type secret" -> setOf("action", "secret_id", "index")
        "launch", "open_app" -> setOf("action", "app", "text")
        "wait" -> setOf("action", "duration")
        "back", "home" -> setOf("action")
        "take_over", "take over", "interact", "note" -> setOf("action", "message")
        else -> return null
    }
    if (fields.keys.any { it !in allowed }) return null
    if (fields["message"] != null && text("message") == null) return null
    if (fields["index"] != null && index("index") == null) return null

    return when (action) {
        "tap", "click", "double tap", "double_tap", "long press", "long_press" -> {
            val pt = point("element")
            val idx = index("index")
            if (pt == null && idx == null) return null
            if (fields["element"] != null && pt == null) return null
            text("message")?.takeIf { it.isNotBlank() }?.let {
                return PhoneAgentAction.TakeOver(it, confirm = true)
            }
            val (x, y) = pt ?: (-1 to -1)
            when (action) {
                "tap", "click" -> PhoneAgentAction.Tap(x, y, idx)
                "double tap", "double_tap" -> PhoneAgentAction.DoubleTap(x, y, idx)
                else -> PhoneAgentAction.LongPress(x, y, idx)
            }
        }
        "swipe" -> {
            val (x1, y1) = point("start") ?: return null
            val (x2, y2) = point("end") ?: return null
            PhoneAgentAction.Swipe(x1, y1, x2, y2)
        }
        "type", "type_name" -> text("text")?.let { PhoneAgentAction.Type(it, index("index")) }
        "type_secret", "type secret" -> {
            val id = text("secret_id")?.trim()?.takeIf { GuiSecretMeta.SECRET_ID_PATTERN.matches(it) } ?: return null
            PhoneAgentAction.TypeSecret(id, index("index"))
        }
        "launch", "open_app" -> {
            val app = (text("app") ?: text("text"))?.takeIf { it.isNotBlank() } ?: return null
            PhoneAgentAction.Launch(app)
        }
        "back" -> PhoneAgentAction.Back
        "home" -> PhoneAgentAction.Home
        "wait" -> {
            val duration = text("duration")
            if (fields.containsKey("duration") && duration == null) return null
            val seconds = duration?.let {
                Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(?:seconds?|s)?").matchEntire(it.trim())
                    ?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
            } ?: 1.0
            if (!seconds.isFinite() || seconds !in 0.1..10.0) return null
            PhoneAgentAction.Wait((seconds * 1000).toLong())
        }
        "take_over", "take over", "interact" -> PhoneAgentAction.TakeOver(text("message").orEmpty().ifBlank { "需要你选择或确认" })
        "note" -> text("message")?.let { PhoneAgentAction.Note(it) }
        else -> null
    }
}

private enum class ArgKind { STRING, ARRAY, INT }

private data class PhoneArgument(val value: String, val kind: ArgKind) {
    fun string(): String? = value.takeIf { kind == ArgKind.STRING }
    fun indexInt(): Int? {
        if (kind != ArgKind.INT) return null
        if (value.length > 1 && value.startsWith('0')) return null
        return value.toIntOrNull()?.takeIf { it in 0..999 }
    }
    fun point(): Pair<Int, Int>? {
        if (kind != ArgKind.ARRAY) return null
        val match = Regex("\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*]").matchEntire(value) ?: return null
        val x = match.groupValues[1].toIntOrNull() ?: return null
        val y = match.groupValues[2].toIntOrNull() ?: return null
        return (x to y).takeIf { x in 0..1000 && y in 0..1000 }
    }
}

/** 参数扫描器支持单双引号、转义、逗号、非负整数索引以及坐标数组，不使用 eval。 */
private class PhoneActionArguments(private val source: String, startOffset: Int = 0) {
    private var offset = startOffset
    fun nextOffset(): Int = offset
    private fun spaces() { while (source.getOrNull(offset)?.isWhitespace() == true) offset++ }

    fun read(): Map<String, PhoneArgument>? {
        val fields = linkedMapOf<String, PhoneArgument>()
        while (offset < source.length) {
            spaces()
            if (source.getOrNull(offset) == ')') {
                offset++
                return fields
            }
            val start = offset
            while (source.getOrNull(offset)?.let { it.isLetterOrDigit() || it == '_' } == true) offset++
            if (offset == start) return null
            val key = source.substring(start, offset)
            spaces()
            if (source.getOrNull(offset++) != '=') return null
            spaces()
            val argument = argument() ?: return null
            if (fields.put(key, argument) != null) return null
            spaces()
            when (source.getOrNull(offset)) {
                ',' -> { offset++; spaces(); if (source.getOrNull(offset) == ')') return null }
                ')' -> Unit
                else -> return null
            }
        }
        return null
    }

    private fun argument(): PhoneArgument? {
        val ch = source.getOrNull(offset) ?: return null
        if (ch == '"' || ch == '\'') {
            offset++
            val text = StringBuilder()
            while (offset < source.length) {
                val c = source[offset++]
                if (c == ch) return PhoneArgument(text.toString(), ArgKind.STRING)
                if (c != '\\') { text.append(c); continue }
                val escaped = source.getOrNull(offset++) ?: return null
                text.append(when (escaped) {
                    'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                    '\\', '"', '\'' -> escaped
                    else -> return null
                })
            }
            return null
        }
        if (ch == '[') {
            val end = source.indexOf(']', offset)
            if (end < 0) return null
            return PhoneArgument(source.substring(offset, end + 1), ArgKind.ARRAY).also { offset = end + 1 }
        }
        if (ch.isDigit()) {
            val start = offset
            while (source.getOrNull(offset)?.isDigit() == true) offset++
            return PhoneArgument(source.substring(start, offset), ArgKind.INT)
        }
        return null
    }
}

internal fun phoneAgentPoint(value: Int, size: Int): Int {
    if (size <= 1) return 0
    return (value.coerceIn(0, 1000).toLong() * (size - 1) / 1000).toInt()
}
