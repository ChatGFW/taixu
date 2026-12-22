package top.wkbin.taixu.harness

/**
 * 漏出工具调用检测器（对照 Mika `LeakedToolCall` 适配，与 [TextToolCallCodec] 互补）。
 *
 * 部分推理网关/兼容中转在原生工具模式下偶发未能把模型工具调用解析为结构化 `tool_calls`，
 * 导致调用标签原样混入正文文本。本检测器只负责识别风险信号（不执行文本里的调用），
 * 仅当同时满足「存在协议标记」与「标记之后出现已知工具名（整词）」时才命中，避免误判普通讨论文本。
 */
object LeakedToolCallDetector {
    /** 常见模型/网关工具调用协议标记（大小写敏感匹配或独立模式）。 */
    private val MARKERS = listOf(
        "<tool_call>",
        "<|tool_call|>",
        "<|call|>",
        "<function_call>",
        "<function=",
        "<invoke name=",
        "<|python_tag|>",
        "[TOOL_CALLS]",
        "<｜tool▁calls▁begin｜>",
        "<｜tool▁call▁begin｜>",
        "<|tool_calls_section_begin|>",
        "<|tool_call_begin|>",
        "[[tool_call]]",
    )

    private val FUNCTIONS_CALL_REGEX = Regex("""\bfunctions\.([A-Za-z0-9_.:-]+)\s*\(""")
    private val JSON_FENCE_CALL_REGEX = Regex("""```(?:json)?\s*\{\s*"name"\s*:\s*"([A-Za-z0-9_.:-]+)"\s*,\s*"arguments"\s*:""", RegexOption.IGNORE_CASE)
    private val TOOL_CALL_PREFIX_REGEX = Regex("""(?:^|\n)\s*tool_call\s*:\s*([A-Za-z0-9_.:-]+)""", RegexOption.IGNORE_CASE)

    /** 默认内置工具名集合（无需 Android Context，供纯 JVM 单测与默认检测路径复用）。 */
    val DEFAULT_KNOWN_TOOLS: Set<String> = HarnessTool.entries.map { HarnessApiMapper.apiName(it) }.toSet() +
        setOf("use_capability", "search_web", "fetch_url", "ask_user", "history_read", "history_search", "load_skill", "load_rule")

    /** 若 [text] 疑似漏出了对 [knownToolNames] 中某个工具的调用，返回命中的工具名；否则返回 null。 */
    fun find(text: String, knownToolNames: Collection<String> = DEFAULT_KNOWN_TOOLS): String? {
        if (text.isBlank() || knownToolNames.isEmpty()) return null
        val toolSet = knownToolNames.asSequence().filter { it.isNotBlank() }.toSet()
        if (toolSet.isEmpty()) return null

        var searchFrom = 0
        while (searchFrom < text.length) {
            val next = MARKERS.mapNotNull { marker ->
                text.indexOf(marker, startIndex = searchFrom).takeIf { it >= 0 }?.let { it to marker.length }
            }.minByOrNull { it.first } ?: break
            val windowEnd = minOf(text.length, next.first + MARKER_PROXIMITY_CHARS)
            val window = text.substring(next.first, windowEnd)
            val hit = findAnchoredToolInWindow(window, toolSet)
            if (hit != null) return hit
            searchFrom = next.first + next.second
        }

        FUNCTIONS_CALL_REGEX.find(text)?.groupValues?.getOrNull(1)?.takeIf { it in toolSet }?.let { return it }
        JSON_FENCE_CALL_REGEX.find(text)?.groupValues?.getOrNull(1)?.takeIf { it in toolSet }?.let { return it }
        TOOL_CALL_PREFIX_REGEX.find(text)?.groupValues?.getOrNull(1)?.takeIf { it in toolSet }?.let { return it }
        return null
    }

    /** 构造单次自动纠偏提示：告知模型刚才的调用未通过原生接口发出。 */
    fun retryPrompt(toolName: String?): String {
        val target = toolName?.takeIf { it.isNotBlank() }?.let { "（检测到 `$it`）" }.orEmpty()
        return "你上一条回复把工具调用原样输出成了文本$target，未被执行。" +
            "请不要输出工具调用标签或 JSON 文本，直接通过原生工具调用接口重新调用所需工具；" +
            "如果任务已完成，请直接用自然语言回答用户。"
    }

    private const val MARKER_PROXIMITY_CHARS = 160

    /**
     * 在标记后的邻近窗口内要求出现语法锚定的工具调用结构（XML 标签/属性、JSON name 字段或调用括号），
     * 避免技术讨论正文同时提及 `<tool_call>` 与常见英文词（如 `read`/`write`）时误报。
     */
    private fun findAnchoredToolInWindow(window: String, toolSet: Set<String>): String? =
        toolSet.mapNotNull { name ->
            anchoredToolRegex(name).find(window)?.let { name to it.range.first }
        }.minByOrNull { it.second }?.first

    private fun anchoredToolRegex(name: String): Regex {
        val esc = Regex.escape(name)
        return Regex(
            "(?:<$esc(?=[\\s>/])|(?:name|function)\\s*=\\s*[\"']?$esc[\"']?(?=[\\s>/]|$)|\"name\"\\s*:\\s*\"$esc\"|(?<![A-Za-z0-9_])$esc\\s*[\\(\\{])",
            RegexOption.IGNORE_CASE,
        )
    }
}
