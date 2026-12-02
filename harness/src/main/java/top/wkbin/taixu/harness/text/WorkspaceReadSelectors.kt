package top.wkbin.taixu.harness.text

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.common.result.AppError
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.harness.WorkspaceToolOperations
import top.wkbin.taixu.harness.core.IntLineRange
import top.wkbin.taixu.harness.core.ReadLineSelector
import top.wkbin.taixu.runtime.environment.HashlineAnchors

/**
 * Executes GJC / claw-code compatible `read` selectors (`conflicts`, `raw`, multi-range `10-25,80-95`)
 * on top of [WorkspaceToolOperations.readTextForEdit], preserving Hashline anchors (`n:h|`).
 */
internal object WorkspaceReadSelectors {

    data class ResolvedSelector(val targetPath: String, val selector: ReadLineSelector)

    fun splitPathOnly(rawPath: String): String = ReadLineSelector.splitInlinePathSelector(rawPath).first

    suspend fun resolve(
        operations: WorkspaceToolOperations,
        rawPath: String,
        args: JsonObject,
    ): ResolvedSelector? {
        val explicit = args["selector"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            require("offset" !in args && "limit" !in args && "query" !in args) {
                "selector 不能与 offset / limit / query 同时使用"
            }
            return ResolvedSelector(rawPath, ReadLineSelector.parse(explicit))
        }
        val (basePath, inlineSelector) = ReadLineSelector.splitInlinePathSelector(rawPath)
        if (inlineSelector == null) return null
        require("offset" !in args && "limit" !in args && "query" !in args) {
            "路径内联 selector 不能与 offset / limit / query 同时使用"
        }
        // If a literal file with `:` actually exists on disk, read it normally instead of splitting.
        if (operations.existsOrNull(rawPath) == true) return null
        return ResolvedSelector(basePath, inlineSelector)
    }

    suspend fun execute(
        operations: WorkspaceToolOperations,
        resolved: ResolvedSelector,
        anchors: Boolean,
    ): AppResult<String> {
        val textResult = operations.readTextForEdit(resolved.targetPath)
        val content = when (textResult) {
            is AppResult.Success -> textResult.data
            is AppResult.Failure -> return textResult
        }
        return when (val selector = resolved.selector) {
            ReadLineSelector.Raw -> AppResult.Success(content)
            is ReadLineSelector.Conflicts -> renderConflicts(resolved.targetPath, content, selector.contextLines, anchors)
            is ReadLineSelector.Ranges -> renderRanges(resolved.targetPath, content, selector.ranges, anchors)
        }
    }

    private fun renderConflicts(
        path: String,
        content: String,
        contextLines: Int,
        anchors: Boolean,
    ): AppResult<String> {
        val lines = HashlineAnchors.logicalLines(content)
        val (conflictCount, ranges) = ReadLineSelector.extractConflictRanges(lines, contextLines)
        if (conflictCount == 0) {
            return AppResult.Success("[文件 $path 共 ${lines.size} 行，未发现 Git 合并冲突标记（<<<<<<< / >>>>>>>）]")
        }
        val body = formatSpans(lines, ranges, anchors)
        val header = "[文件 $path 共 ${lines.size} 行，定位到 $conflictCount 处 Git 合并冲突" +
            (if (anchors) "；hash=${HashlineAnchors.HASH_ID}" else "") + "]\n"
        return AppResult.Success(header + body)
    }

    private fun renderRanges(
        path: String,
        content: String,
        ranges: List<IntLineRange>,
        anchors: Boolean,
    ): AppResult<String> {
        val lines = HashlineAnchors.logicalLines(content)
        if (lines.isEmpty()) {
            return AppResult.Success(HashlineAnchors.rangeHeader(path, 0, 0, 0, truncated = false))
        }
        val clamped = ranges.mapNotNull { r ->
            if (r.startLine > lines.size) null
            else IntLineRange(r.startLine, r.endLine.coerceAtMost(lines.size))
        }
        if (clamped.isEmpty()) {
            return AppResult.Failure(
                AppError(ErrorCode.IO, "selector 起始行超出文件总行数（共 ${lines.size} 行）"),
            )
        }
        val header = "[文件 $path 共 ${lines.size} 行，按 selector 精读区间 ${clamped.joinToString(",") { "${it.startLine}-${it.endLine}" }}" +
            (if (anchors) "；hash=${HashlineAnchors.HASH_ID}" else "") + "]\n"
        return AppResult.Success(header + formatSpans(lines, clamped, anchors))
    }

    private fun formatSpans(
        lines: List<String>,
        ranges: List<IntLineRange>,
        anchors: Boolean,
    ): String = buildString {
        var budgetRemaining = ReadLineSelector.MAX_SELECTED_LINES
        var previousEnd = 0
        for (range in ranges) {
            if (budgetRemaining <= 0) {
                append("\n... [已达单次 selector 精读上限 ${ReadLineSelector.MAX_SELECTED_LINES} 行，剩余区间请分批读取] ...")
                break
            }
            if (previousEnd > 0 && range.startLine > previousEnd + 1) {
                append("\n... [第 ${previousEnd + 1}-${range.startLine - 1} 行已省略] ...\n")
            } else if (previousEnd > 0) {
                append('\n')
            }
            val count = minOf(range.lineCount, budgetRemaining)
            val slice = lines.subList(range.startLine - 1, range.startLine - 1 + count)
            if (anchors) {
                append(HashlineAnchors.formatBody(slice, range.startLine))
            } else {
                append(slice.mapIndexed { idx, line -> "${range.startLine + idx}|${HashlineAnchors.normalizeLine(line)}" }.joinToString("\n"))
            }
            budgetRemaining -= count
            previousEnd = range.startLine + count - 1
            if (count < range.lineCount) {
                append("\n... [已达单次 selector 精读上限 ${ReadLineSelector.MAX_SELECTED_LINES} 行，续读可用 selector=\"${previousEnd + 1}-${range.endLine}\"] ...")
                break
            }
        }
    }
}
