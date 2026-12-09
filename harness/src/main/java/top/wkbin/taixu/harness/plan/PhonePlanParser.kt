package top.wkbin.taixu.harness.plan

import top.wkbin.taixu.core.datastore.GuiSecretMeta

/**
 * 多步 `<plan>...</plan>` DSL 安全解析器（无 eval，严守 ASCII 标签边界与单步预算）。
 */
internal object PhonePlanParser {
    const val MAX_PLAN_STEPS: Int = 8
    private const val MAX_RAW_CHARS: Int = 32_768
    private val PLAN_TAG_REGEX = Regex("<plan>([\\s\\S]*?)</plan>")
    private val MEMORY_TAG_REGEX = Regex("<add_memory>([\\s\\S]*?)</add_memory>")

    fun containsPlanTag(raw: String): Boolean =
        raw.contains("<plan>") || raw.contains("</plan>")

    fun parse(raw: String): PhonePlan? {
        if (raw.length > MAX_RAW_CHARS) return null
        val blocks = PLAN_TAG_REGEX.findAll(raw).toList()
        if (blocks.size != 1) return null
        val body = blocks.single().groupValues[1]
        if (MEMORY_TAG_REGEX.containsMatchIn(body) ||
            body.contains("<add_memory>") ||
            body.contains("</add_memory>") ||
            body.contains("<answer>") ||
            body.contains("</answer>")
        ) {
            return null
        }

        val steps = scanPlanCalls(body) ?: return null
        if (steps.isEmpty() || steps.size > MAX_PLAN_STEPS) return null
        return PhonePlan(steps = steps)
    }

    private fun scanPlanCalls(source: String): List<PhonePlanStep>? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        var cursor = 0
        val out = ArrayList<PhonePlanStep>(MAX_PLAN_STEPS)
        while (cursor < source.length) {
            while (cursor < source.length && source[cursor].isWhitespace()) cursor++
            if (cursor >= source.length) break
            if (source.startsWith("```", cursor)) {
                val nl = source.indexOf('\n', cursor)
                cursor = if (nl >= 0) nl + 1 else source.length
                continue
            }
            val head = Regex("^do\\s*\\(").find(source.substring(cursor)) ?: return null
            val scanner = PlanArgScanner(source, cursor + head.range.last + 1)
            val fields = scanner.read() ?: return null
            val step = buildStep(fields) ?: return null
            out += step
            cursor = scanner.nextOffset()
            if (out.size > MAX_PLAN_STEPS) return null
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun buildStep(fields: Map<String, PlanArg>): PhonePlanStep? {
        val action = fields["action"]?.string()?.trim()?.lowercase() ?: return null
        return when (action) {
            "tap", "click", "double tap", "double_tap", "long press", "long_press" -> {
                val allowed = setOf("action", "index", "text", "text_contains", "desc", "id", "class", "clickable", "editable", "nth")
                if (fields.keys.any { it !in allowed }) return null
                val selector = parseSelector(fields, useTargetAliases = false) ?: return null
                if (selector.isEmpty()) return null
                PhonePlanStep.TapTarget(
                    selector = selector,
                    doubleTap = action == "double tap" || action == "double_tap",
                    longPress = action == "long press" || action == "long_press",
                )
            }
            "type", "type_name" -> {
                val allowed = setOf("action", "text", "index", "target_text", "target_contains", "desc", "id", "class", "nth")
                if (fields.keys.any { it !in allowed }) return null
                val input = fields["text"]?.string() ?: return null
                val selector = parseSelector(fields, useTargetAliases = true) ?: return null
                PhonePlanStep.TypeTarget(
                    selector = selector.takeUnless { it.isEmpty() },
                    text = input,
                )
            }
            "type_secret", "type secret" -> {
                val allowed = setOf("action", "secret_id", "index", "target_text", "desc", "id", "nth")
                if (fields.keys.any { it !in allowed }) return null
                val secretId = fields["secret_id"]?.string()?.trim()
                    ?.takeIf { GuiSecretMeta.SECRET_ID_PATTERN.matches(it) } ?: return null
                val selector = parseSelector(fields, useTargetAliases = true) ?: return null
                PhonePlanStep.TypeSecretTarget(
                    selector = selector.takeUnless { it.isEmpty() },
                    secretId = secretId,
                )
            }
            "swipe" -> {
                if (fields.keys.any { it !in setOf("action", "start", "end") }) return null
                val (x1, y1) = fields["start"]?.point() ?: return null
                val (x2, y2) = fields["end"]?.point() ?: return null
                PhonePlanStep.SwipeAction(x1, y1, x2, y2)
            }
            "back", "home" -> {
                if (fields.keys.any { it != "action" }) return null
                PhonePlanStep.PressKey(action)
            }
            "launch", "open_app" -> {
                if (fields.keys.any { it !in setOf("action", "app", "text") }) return null
                val app = (fields["app"]?.string() ?: fields["text"]?.string())?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                PhonePlanStep.LaunchApp(app)
            }
            "waitfor", "wait_for" -> {
                val allowed = setOf("action", "text", "text_contains", "desc", "id", "gone_text", "gone_id", "pkg", "exact", "timeout_ms", "poll_ms")
                if (fields.keys.any { it !in allowed }) return null
                val condition = parseCondition(fields) ?: return null
                val timeoutMs = fields["timeout_ms"]?.nonNegInt()?.toLong()?.coerceIn(200L, 10_000L)
                    ?: if (fields.containsKey("timeout_ms")) return null else 3_500L
                val pollMs = fields["poll_ms"]?.nonNegInt()?.toLong()?.coerceIn(100L, 2_000L)
                    ?: if (fields.containsKey("poll_ms")) return null else 250L
                PhonePlanStep.WaitFor(condition = condition, timeoutMs = timeoutMs, pollMs = pollMs)
            }
            "assert" -> {
                val allowed = setOf("action", "text", "text_contains", "desc", "id", "gone_text", "gone_id", "pkg", "exact", "message")
                if (fields.keys.any { it !in allowed }) return null
                val condition = parseCondition(fields) ?: return null
                val msg = fields["message"]?.string().orEmpty()
                if (fields.containsKey("message") && fields["message"]?.string() == null) return null
                PhonePlanStep.AssertCondition(condition = condition, message = msg)
            }
            "dismisspopup", "dismiss_popup" -> {
                if (fields.keys.any { it !in setOf("action", "max_attempts") }) return null
                val attempts = fields["max_attempts"]?.nonNegInt()?.coerceIn(1, 3)
                    ?: if (fields.containsKey("max_attempts")) return null else 1
                PhonePlanStep.DismissPopup(attempts)
            }
            else -> null
        }
    }

    private fun parseSelector(fields: Map<String, PlanArg>, useTargetAliases: Boolean): PhoneSelector? {
        fun optStr(key: String): Pair<Boolean, String?> {
            val arg = fields[key] ?: return true to null
            val v = arg.string() ?: return false to null
            return true to v
        }
        val index = if (fields.containsKey("index")) {
            fields["index"]?.nonNegInt()?.takeIf { it in 0..999 } ?: return null
        } else null
        val nth = if (fields.containsKey("nth")) {
            fields["nth"]?.nonNegInt()?.takeIf { it in 0..20 } ?: return null
        } else 0

        val textKey = if (useTargetAliases) "target_text" else "text"
        val containsKey = if (useTargetAliases) "target_contains" else "text_contains"
        val (okText, text) = optStr(textKey); if (!okText) return null
        val (okContains, contains) = optStr(containsKey); if (!okContains) return null
        val (okDesc, desc) = optStr("desc"); if (!okDesc) return null
        val (okId, resId) = optStr("id"); if (!okId) return null
        val (okCls, cls) = optStr("class"); if (!okCls) return null

        val clickable = fields["clickable"]?.boolValue()
        if (fields.containsKey("clickable") && clickable == null) return null
        val editable = fields["editable"]?.boolValue()
        if (fields.containsKey("editable") && editable == null) return null

        return PhoneSelector(
            index = index,
            text = text,
            textContains = contains,
            contentDesc = desc,
            resourceId = resId,
            className = cls,
            clickable = clickable,
            editable = editable,
            nth = nth,
        )
    }

    private fun parseCondition(fields: Map<String, PlanArg>): PhonePlanCondition? {
        val conds = mutableListOf<PhonePlanCondition>()
        val exact = fields["exact"]?.boolValue() ?: if (fields.containsKey("exact")) return null else false
        fields["pkg"]?.let { arg ->
            val pkg = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.PackageIs(pkg)
        }
        fields["text"]?.let { arg ->
            val t = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.TextVisible(t, exact = exact)
        }
        fields["text_contains"]?.let { arg ->
            val t = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.NodePresent(PhoneSelector(textContains = t))
        }
        fields["desc"]?.let { arg ->
            val d = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.NodePresent(PhoneSelector(contentDesc = d))
        }
        fields["id"]?.let { arg ->
            val id = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.NodePresent(PhoneSelector(resourceId = id))
        }
        fields["gone_text"]?.let { arg ->
            val gt = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.NodeGone(PhoneSelector(textContains = gt))
        }
        fields["gone_id"]?.let { arg ->
            val gid = arg.string()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            conds += PhonePlanCondition.NodeGone(PhoneSelector(resourceId = gid))
        }
        return when (conds.size) {
            0 -> null
            1 -> conds.single()
            else -> PhonePlanCondition.AllOf(conds)
        }
    }
}

private enum class PlanArgKind { STRING, ARRAY, INT, BOOL }

private data class PlanArg(val value: String, val kind: PlanArgKind) {
    fun string(): String? = value.takeIf { kind == PlanArgKind.STRING }
    fun nonNegInt(): Int? {
        if (kind != PlanArgKind.INT) return null
        if (value.length > 1 && value.startsWith('0')) return null
        return value.toIntOrNull()?.takeIf { it >= 0 }
    }
    fun boolValue(): Boolean? = when {
        kind != PlanArgKind.BOOL -> null
        value == "true" -> true
        value == "false" -> false
        else -> null
    }
    fun point(): Pair<Int, Int>? {
        if (kind != PlanArgKind.ARRAY) return null
        val m = Regex("\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*]").matchEntire(value) ?: return null
        val x = m.groupValues[1].toIntOrNull() ?: return null
        val y = m.groupValues[2].toIntOrNull() ?: return null
        return (x to y).takeIf { x in 0..1000 && y in 0..1000 }
    }
}

private class PlanArgScanner(private val source: String, start: Int) {
    private var offset = start
    fun nextOffset(): Int = offset
    private fun skipSpaces() { while (source.getOrNull(offset)?.isWhitespace() == true) offset++ }

    fun read(): Map<String, PlanArg>? {
        val out = linkedMapOf<String, PlanArg>()
        while (offset < source.length) {
            skipSpaces()
            if (source.getOrNull(offset) == ')') {
                offset++
                return out
            }
            val start = offset
            while (source.getOrNull(offset)?.let { it.isLetterOrDigit() || it == '_' } == true) offset++
            if (offset == start) return null
            val key = source.substring(start, offset)
            skipSpaces()
            if (source.getOrNull(offset++) != '=') return null
            skipSpaces()
            val arg = readArg() ?: return null
            if (out.put(key, arg) != null) return null
            skipSpaces()
            when (source.getOrNull(offset)) {
                ',' -> {
                    offset++
                    skipSpaces()
                    if (source.getOrNull(offset) == ')') return null
                }
                ')' -> Unit
                else -> return null
            }
        }
        return null
    }

    private fun readArg(): PlanArg? {
        val ch = source.getOrNull(offset) ?: return null
        if (ch == '"' || ch == '\'') {
            offset++
            val sb = StringBuilder()
            while (offset < source.length) {
                val c = source[offset++]
                if (c == ch) return PlanArg(sb.toString(), PlanArgKind.STRING)
                if (c != '\\') { sb.append(c); continue }
                val esc = source.getOrNull(offset++) ?: return null
                when (esc) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    else -> sb.append(esc)
                }
            }
            return null
        }
        if (ch == '[') {
            val end = source.indexOf(']', offset)
            if (end < 0) return null
            val text = source.substring(offset, end + 1)
            offset = end + 1
            return PlanArg(text, PlanArgKind.ARRAY)
        }
        if (ch.isDigit()) {
            val start = offset
            while (source.getOrNull(offset)?.isDigit() == true) offset++
            return PlanArg(source.substring(start, offset), PlanArgKind.INT)
        }
        if (source.startsWith("true", offset)) {
            offset += 4
            return PlanArg("true", PlanArgKind.BOOL)
        }
        if (source.startsWith("false", offset)) {
            offset += 5
            return PlanArg("false", PlanArgKind.BOOL)
        }
        return null
    }
}
