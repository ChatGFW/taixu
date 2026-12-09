package top.wkbin.taixu.harness.skill

/**
 * 确定性技能参数提取器：在进入 VLM 前尝试零模型开销地从自然语言 [goal] 中抽取脚本参数，
 * 支持：
 * 1. 无参脚本的目标精确/高度相似匹配；
 * 2. 显式 `key=value` / `key：value` 键值赋值；
 * 3. 引号包裹字面量（`「...」` / `“...”` / `"..."` / `'...'`）按参数声明顺序绑定；
 * 4. 单参场景下的中文动词后缀抽取（如「搜索周报」「新建会议纪要」「发给张三」）。
 */
object PhoneSkillParamExtractor {

    data class ExtractionResult(
        val params: Map<String, String>,
        val matchedBy: String,
    )

    fun extract(
        skill: PhoneSkillRecord,
        script: PhoneSkillScript,
        goal: String,
        explicitParams: Map<String, String> = emptyMap(),
    ): ExtractionResult? {
        val required = script.parameters
        val normalizedGoal = normalize(goal)
        if (normalizedGoal.isBlank() && explicitParams.isEmpty()) return null

        if (required.isEmpty()) {
            if (explicitParams.isNotEmpty()) return null
            if (!matchesZeroParamGoal(skill, normalizedGoal)) return null
            return ExtractionResult(params = emptyMap(), matchedBy = "zero-param")
        }

        val bound = linkedMapOf<String, String>()
        // 1. 显式传入实参
        for ((k, v) in explicitParams) {
            val cleaned = sanitizeParamValue(k, v) ?: return null
            bound[k] = cleaned
        }

        // 2. 从目标文本中解析 key=value / key:value / key：value
        val matchedSources = mutableListOf<String>()
        if (bound.isNotEmpty()) matchedSources += "explicit"
        for (param in required) {
            if (param.name in bound) continue
            val value = extractKeyedValue(goal, param)
            if (value != null) {
                val cleaned = sanitizeParamValue(param.name, value) ?: return null
                bound[param.name] = cleaned
                matchedSources += "keyed"
            }
        }

        // 3. 对剩余未绑定参数，按顺序消费引号字面量
        val remaining = required.filter { it.name !in bound }
        if (remaining.isNotEmpty()) {
            val quoted = extractQuotedTokens(goal)
            if (quoted.size >= remaining.size) {
                remaining.forEachIndexed { idx, param ->
                    val cleaned = sanitizeParamValue(param.name, quoted[idx]) ?: return null
                    bound[param.name] = cleaned
                }
                matchedSources += "quoted"
            }
        }

        // 4. 单参回退：识别触发词 / 动词后的尾随内容（仅当技能本身与目标相关时启用）
        val stillMissing = required.filter { it.name !in bound }
        if (stillMissing.size == 1 && required.size == 1 && isGoalRelevant(skill, normalizedGoal)) {
            val single = stillMissing.first()
            val candidate = extractSingleVerbTail(skill, goal, single)
            if (candidate != null) {
                val cleaned = sanitizeParamValue(single.name, candidate) ?: return null
                bound[single.name] = cleaned
                matchedSources += "verb-tail"
            }
        }

        val expectedKeys = required.map { it.name }.toSet()
        if (bound.keys != expectedKeys) return null
        if (!isGoalRelevant(skill, normalizedGoal) && explicitParams.isEmpty() && !matchedSources.contains("keyed")) {
            return null
        }

        return ExtractionResult(
            params = bound,
            matchedBy = matchedSources.distinct().joinToString("+").ifEmpty { "extracted" },
        )
    }

    private fun matchesZeroParamGoal(skill: PhoneSkillRecord, normalizedGoal: String): Boolean {
        val candidates = listOf(skill.displayName, skill.whenToUse)
            .map(::normalize)
            .filter { it.isNotBlank() }
        if (candidates.any { it == normalizedGoal }) return true
        return candidates.any { tokenSimilarity(it, normalizedGoal) >= ZERO_PARAM_SIMILARITY_THRESHOLD }
    }

    private fun isGoalRelevant(skill: PhoneSkillRecord, normalizedGoal: String): Boolean {
        if (normalizedGoal.isBlank()) return false
        val anchors = listOf(skill.displayName, skill.whenToUse, skill.description)
            .map(::normalize)
            .filter { it.isNotBlank() }
        if (anchors.any { normalizedGoal.contains(it) || it.contains(normalizedGoal) }) return true
        return anchors.any { anchor ->
            val anchorKeywords = extractKeywords(anchor)
            val goalKeywords = extractKeywords(normalizedGoal)
            anchorKeywords.isNotEmpty() && anchorKeywords.any { kw -> goalKeywords.any { it.contains(kw) || kw.contains(it) } }
        }
    }

    private fun extractKeyedValue(goal: String, param: SkillScriptParameter): String? {
        val keys = listOfNotNull(
            param.name.takeIf { it.isNotBlank() },
            param.label.takeIf { it.isNotBlank() && it != param.name },
        )
        for (key in keys) {
            val escaped = Regex.escape(key)
            val pattern = Regex(
                """(?:^|[\s,，;；])$escaped\s*[:=：]\s*(?:「([^」]+)」|“([^”]+)”|"([^"]+)"|'([^']+)'|([^\s,，;；]+))""",
                RegexOption.IGNORE_CASE,
            )
            val match = pattern.find(goal) ?: continue
            val value = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun extractQuotedTokens(goal: String): List<String> =
        QUOTED_TOKEN_REGEX.findAll(goal)
            .mapNotNull { match ->
                match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()
            }
            .filter { it.isNotBlank() }
            .toList()

    private fun extractSingleVerbTail(
        skill: PhoneSkillRecord,
        goal: String,
        param: SkillScriptParameter,
    ): String? {
        val trimmed = goal.trim()
        val quoted = extractQuotedTokens(trimmed)
        if (quoted.size == 1) return quoted.first()

        // 若目标中含有技能展示名，先截断至展示名之后再抽取后缀参数，防止「打开<技能名>」误把技能名本身当成参数值
        val displayPrefix = skill.displayName.trim()
        val working = if (displayPrefix.length >= 2) {
            val idx = trimmed.indexOf(displayPrefix, ignoreCase = true)
            if (idx >= 0) {
                trimmed.substring(idx + displayPrefix.length).trim(' ', '：', ':', '，', ',')
            } else {
                trimmed
            }
        } else {
            trimmed
        }
        if (working.isBlank()) return null

        val labelHint = param.label.trim().takeIf { it.length in 1..8 }
        val verbMatch = VERB_TAIL_REGEX.find(working)
        var tail = if (verbMatch != null) {
            verbMatch.groupValues[1].trim(' ', '。', '.', '！', '!', '，', ',')
        } else if (working != trimmed) {
            working.trimStart('为', '是', ' ').trim(' ', '。', '.', '！', '!', '，', ',')
        } else {
            return null
        }
        if (labelHint != null && tail.startsWith(labelHint)) {
            tail = tail.removePrefix(labelHint).trim(' ', '：', ':', '为', '是')
        }
        val nTail = normalize(tail)
        val nDisplay = normalize(skill.displayName)
        if (nTail.isBlank() || tail == labelHint || nTail == nDisplay || (nDisplay.isNotEmpty() && nDisplay.contains(nTail))) {
            return null
        }
        return tail
    }

    private fun sanitizeParamValue(key: String, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PARAM_LENGTH) return null
        if (trimmed.any { it < ' ' && it != '\t' }) return null
        if (PhoneSkillSanitizer.containsSecretFieldReference(key) ||
            PhoneSkillSanitizer.containsSecretFieldReference(trimmed)
        ) {
            return null
        }
        return trimmed
    }

    private fun normalize(raw: String): String =
        raw.trim().lowercase().replace(Regex("""[\s，,。\.！？!?:：]+"""), " ").trim()

    private fun extractKeywords(normalized: String): Set<String> =
        normalized.split(' ').filter { it.length >= 2 }.toSet()

    private fun tokenSimilarity(a: String, b: String): Double {
        val setA = a.toSet()
        val setB = b.toSet()
        if (setA.isEmpty() || setB.isEmpty()) return 0.0
        val inter = setA.intersect(setB).size.toDouble()
        val union = setA.union(setB).size.toDouble()
        return inter / union
    }

    private const val MAX_PARAM_LENGTH = 256
    private const val ZERO_PARAM_SIMILARITY_THRESHOLD = 0.8
    private val QUOTED_TOKEN_REGEX = Regex("""「([^」]+)」|“([^”]+)”|"([^"]+)"|'([^']+)'""")
    private val VERB_TAIL_REGEX = Regex(
        """(?:搜索|查找|查询|输入|填入|填写|新建|创建|打开|设为|改为|命名为|发给|发送|search\s+for|search|find|type|create)\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
}
