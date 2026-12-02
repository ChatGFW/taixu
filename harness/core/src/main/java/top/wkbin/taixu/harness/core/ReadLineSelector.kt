package top.wkbin.taixu.harness.core

data class IntLineRange(val startLine: Int, val endLine: Int) {
    init {
        require(startLine >= 1 && endLine >= startLine) { "Invalid line range: $startLine..$endLine" }
    }
    val lineCount: Int get() = endLine - startLine + 1
}

sealed interface ReadLineSelector {
    data object Raw : ReadLineSelector
    data class Conflicts(val contextLines: Int = DEFAULT_CONFLICT_CONTEXT) : ReadLineSelector
    data class Ranges(val ranges: List<IntLineRange>) : ReadLineSelector

    companion object {
        const val DEFAULT_CONFLICT_CONTEXT = 3
        const val MAX_SELECTED_LINES = 800

        /**
         * Parses GJC / claw-code compatible line selectors (with or without leading `:`):
         * - `"conflicts"` / `":conflicts"` -> git merge conflict hunks with context
         * - `"raw"` / `":raw"` -> verbatim raw text without line anchors
         * - `"50"` -> single line 50
         * - `"50-200"` -> lines 50..200 inclusive
         * - `"50+150"` -> 150 lines starting at line 50 (`50..199`)
         * - `"5-16,960-973"` -> multiple sorted, merged ranges
         */
        fun parse(rawSelector: String): ReadLineSelector {
            val cleaned = rawSelector.trim().removePrefix(":").trim()
            require(cleaned.isNotEmpty()) { "selector 不能为空（支持 conflicts、raw、或行区间如 10-30,120-140 / 50+20）" }
            return when (cleaned.lowercase()) {
                "raw" -> Raw
                "conflicts" -> Conflicts()
                else -> parseRanges(cleaned)
            }
        }

        /**
         * Splits inline `path:selector` (e.g. `src/Main.kt:conflicts` or `src/Main.kt:10-40`)
         * only when the suffix is a valid selector and not a Windows drive letter (`C:/...`).
         */
        fun splitInlinePathSelector(rawPath: String): Pair<String, ReadLineSelector?> {
            val trimmed = rawPath.trim()
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx <= 1 || colonIdx == trimmed.lastIndex) return trimmed to null
            val candidatePath = trimmed.substring(0, colonIdx)
            val candidateSelector = trimmed.substring(colonIdx + 1)
            if ('/' in candidateSelector || '\\' in candidateSelector) return trimmed to null
            val parsed = runCatching { parse(candidateSelector) }.getOrNull() ?: return trimmed to null
            return candidatePath to parsed
        }

        /** Locates `<<<<<<<` .. `>>>>>>>` conflict blocks (1-indexed inclusive ranges with context). */
        fun extractConflictRanges(
            lines: List<String>,
            contextLines: Int = DEFAULT_CONFLICT_CONTEXT,
        ): Pair<Int, List<IntLineRange>> {
            if (lines.isEmpty()) return 0 to emptyList()
            val rawConflictSpans = ArrayList<IntLineRange>()
            var openStart: Int? = null
            for (i in lines.indices) {
                val line = lines[i]
                if (line.startsWith("<<<<<<<") && openStart == null) {
                    openStart = i + 1
                } else if (line.startsWith(">>>>>>>") && openStart != null) {
                    val start = (openStart - contextLines).coerceAtLeast(1)
                    val end = (i + 1 + contextLines).coerceAtMost(lines.size)
                    rawConflictSpans += IntLineRange(start, end)
                    openStart = null
                }
            }
            // Handle unclosed trailing conflict marker gracefully
            if (openStart != null) {
                val start = (openStart - contextLines).coerceAtLeast(1)
                rawConflictSpans += IntLineRange(start, lines.size)
            }
            if (rawConflictSpans.isEmpty()) return 0 to emptyList()
            return rawConflictSpans.size to mergeRanges(rawConflictSpans)
        }

        private fun parseRanges(spec: String): Ranges {
            val parsed = spec.split(',').mapNotNull { token ->
                val part = token.trim()
                if (part.isEmpty()) null else parseSingleRange(part)
            }
            require(parsed.isNotEmpty()) { "selector 未包含有效行区间：$spec" }
            return Ranges(mergeRanges(parsed.sortedBy { it.startLine }))
        }

        private fun parseSingleRange(token: String): IntLineRange {
            val plusIdx = token.indexOf('+')
            if (plusIdx >= 0) {
                val start = token.substring(0, plusIdx).toIntOrNull()
                    ?: throw IllegalArgumentException("selector 行号格式非法：$token")
                val count = token.substring(plusIdx + 1).toIntOrNull()
                    ?: throw IllegalArgumentException("selector 行数格式非法：$token")
                require(start >= 1 && count >= 1) { "selector 行号与行数必须 >= 1：$token" }
                val end = (start.toLong() + count.toLong() - 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                return IntLineRange(start, end)
            }
            val dashIdx = token.indexOf('-')
            if (dashIdx >= 0) {
                require(dashIdx > 0) { "selector 行号不能为负数：$token" }
                val start = token.substring(0, dashIdx).toIntOrNull()
                    ?: throw IllegalArgumentException("selector 起始行格式非法：$token")
                val end = token.substring(dashIdx + 1).toIntOrNull()
                    ?: throw IllegalArgumentException("selector 结束行格式非法：$token")
                require(start >= 1 && end >= start) { "selector 区间需满足 1 <= start <= end：$token" }
                return IntLineRange(start, end)
            }
            val single = token.toIntOrNull()
                ?: throw IllegalArgumentException("未知的 selector：$token（支持 conflicts、raw、或如 10-30 / 50+20）")
            require(single >= 1) { "selector 行号必须 >= 1：$token" }
            return IntLineRange(single, single)
        }

        fun mergeRanges(sortedRanges: List<IntLineRange>): List<IntLineRange> {
            if (sortedRanges.size <= 1) return sortedRanges
            val merged = ArrayList<IntLineRange>(sortedRanges.size)
            for (range in sortedRanges.sortedBy { it.startLine }) {
                val last = merged.lastOrNull()
                if (last != null && range.startLine <= last.endLine + 1) {
                    merged[merged.lastIndex] = IntLineRange(last.startLine, maxOf(last.endLine, range.endLine))
                } else {
                    merged += range
                }
            }
            return merged
        }
    }
}
