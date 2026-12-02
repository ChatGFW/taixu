package top.wkbin.taixu.harness.plugins

import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.model.WorkspaceCleanupPlan
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.plugin.api.PluginDescriptor
import top.wkbin.taixu.plugin.api.PluginExtension
import top.wkbin.taixu.plugin.api.PluginExtensionPoint
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine

private val CLEANUP_TOOLS = listOf("inventory", "plan", "apply", "trash-list", "trash-restore", "trash-purge")
private const val MAX_PLAN_ITEMS = 60
private const val MAX_OUTPUT_CHARS = 12_000

/**
 * 工作区清理插件：Agent 先读登记清单与历史清理日志，再由宿主生成分级计划；
 * 执行与回收站操作走插件审批门控，未登记/受保护文件由引擎硬性拒绝。
 */
fun workspaceCleanupPlugin(engine: WorkspaceCleanupEngine): HarnessPlugin = HarnessPlugin(
    descriptor = PluginDescriptor(
        id = "taixu.workspace-cleanup",
        version = "1.0.0",
        extensions = CLEANUP_TOOLS.map { PluginExtension(it, PluginExtensionPoint.TOOL) },
    ),
    tools = listOf(
        PluginTool(
            id = "inventory",
            description = "清理前必读：汇总工作区文件登记表（分类/体积）、未登记文件（默认保留）、托管临时区 .taixu-tmp/、回收站占用与最近清理日志。只读。",
            schema = workspaceOnlySchema(),
        ) { request ->
            val inv = engine.inspectInventory(workspaceOf(request))
            val text = buildString {
                appendLine("工作区：${inv.workspace}")
                appendLine("已登记：${inv.registeredCount} 个 / ${fmt(inv.registeredBytes)}")
                appendLine("未登记（默认保留，不会自动清理）：${inv.unregisteredCount} 个 / ${fmt(inv.unregisteredBytes)}")
                appendLine("托管临时区：${inv.managedTempCount} 个 / ${fmt(inv.managedTempBytes)}")
                appendLine("回收站：${inv.trashBatchCount} 批 / ${fmt(inv.trashBytes)}")
                if (inv.categoryBreakdown.isNotEmpty()) {
                    appendLine("分类：" + inv.categoryBreakdown.entries.joinToString("，") { (c, v) -> "${c.name} ${v.first}个/${fmt(v.second)}" })
                }
                if (inv.recentLogs.isEmpty()) appendLine("最近清理：无")
                else {
                    appendLine("最近清理：")
                    inv.recentLogs.take(5).forEach { appendLine("- ${it.executedAt} ${it.summary}${it.trashBatchId?.let { b -> " · 回收站批次 $b" }.orEmpty()}") }
                }
            }
            PluginToolOutput(true, text.take(MAX_OUTPUT_CHARS))
        },
        PluginTool(
            id = "plan",
            description = "生成分级清理计划（不删除任何文件）：LOW_RISK 低风险 / RECOMMENDED 推荐 / REVIEW_ONLY 需逐项确认 / PROTECTED 禁止。返回 plan_id，需把计划展示给用户确认后再 apply。当前会话登记的文件自动受保护。",
            schema = workspaceOnlySchema(),
        ) { request ->
            val plan = engine.generatePlan(workspaceOf(request), activeSessionIds = setOf(request.sessionId).filter { it.isNotBlank() }.toSet())
            PluginToolOutput(true, renderPlan(plan).take(MAX_OUTPUT_CHARS))
        },
        PluginTool(
            id = "apply",
            description = "按 plan_id 执行清理（需用户已确认计划）。默认只处理 LOW_RISK；可用 tiers 扩展到 RECOMMENDED/REVIEW_ONLY，或用 paths 精确指定。PROTECTED 文件一律拒绝。默认移入回收站可撤销；mode=direct 直接释放空间。",
            schema = pluginObjectSchema(
                required = listOf("plan_id"),
                properties = mapOf(
                    "plan_id" to pluginStringProperty("plan 返回的计划 ID"),
                    "tiers" to pluginStringArrayProperty("要清理的分级，默认 [\"LOW_RISK\"]", "LOW_RISK / RECOMMENDED / REVIEW_ONLY"),
                    "paths" to pluginStringArrayProperty("精确指定的相对路径；提供后忽略 tiers", "工作区相对路径"),
                    "mode" to pluginStringProperty("可选：trash（默认按推荐）或 direct（直接删除不进回收站）"),
                ),
            ),
        ) { request ->
            val planId = request.arguments["plan_id"]?.jsonPrimitive?.content.orEmpty()
            val tiers = stringList(request.arguments, "tiers")
                .mapNotNull { runCatching { WorkspaceCleanupTier.valueOf(it.trim().uppercase()) }.getOrNull() }
                .filter { it != WorkspaceCleanupTier.PROTECTED }.toSet()
                .ifEmpty { setOf(WorkspaceCleanupTier.LOW_RISK) }
            val paths = stringList(request.arguments, "paths").takeIf { it.isNotEmpty() }?.toSet()
            val mode = when (request.arguments["mode"]?.jsonPrimitive?.content?.trim()?.lowercase()) {
                "direct" -> WorkspaceDeletionMode.DIRECT
                "trash" -> WorkspaceDeletionMode.TRASH
                else -> null
            }
            when (val result = engine.applyPlan(planId, paths, tiers, mode, request.sessionId.ifBlank { null })) {
                is AppResult.Success -> PluginToolOutput(true, buildString {
                    append("清理完成：").append(result.data.summary)
                    result.data.trashBatchId?.let { append("\n回收站批次：").append(it).append(" （7 天内可用 trash-restore 撤销）") }
                    if (result.data.trashedBytes > 0) append("\n提示：回收站文件仍占用空间，需 trash-purge 后才真正释放。")
                })
                is AppResult.Failure -> PluginToolOutput(false, "清理未执行：${result.error.message}")
            }
        },
        PluginTool(
            id = "trash-list",
            description = "列出工作区回收站批次（批次 ID、文件数、占用、到期时间）。只读。",
            schema = workspaceOnlySchema(),
        ) { request ->
            val batches = engine.listTrashBatches(workspaceOf(request))
            val text = if (batches.isEmpty()) "回收站为空" else batches.joinToString("\n") {
                "${it.batchId} · ${it.entries.size} 个 · ${fmt(it.totalBytes)} · 到期 ${it.expiresAt}"
            }
            PluginToolOutput(true, text.take(MAX_OUTPUT_CHARS))
        },
        PluginTool(
            id = "trash-restore",
            description = "按批次撤销清理，把回收站文件恢复到原路径；原路径已存在同名文件时跳过且不覆盖。",
            schema = batchSchema(required = true),
        ) { request ->
            val batchId = request.arguments["batch_id"]?.jsonPrimitive?.content.orEmpty()
            when (val r = engine.restoreTrashBatch(workspaceOf(request), batchId)) {
                is AppResult.Success -> PluginToolOutput(true,
                    "已恢复 ${r.data.restoredCount} 个（${fmt(r.data.restoredBytes)}），跳过 ${r.data.skippedCount} 个同名冲突，失败 ${r.data.failedCount} 个")
                is AppResult.Failure -> PluginToolOutput(false, "恢复失败：${r.error.message}")
            }
        },
        PluginTool(
            id = "trash-purge",
            description = "永久清空回收站以真正释放磁盘空间（不可撤销）。提供 batch_id 只清该批次，省略则清空全部。",
            schema = batchSchema(required = false),
        ) { request ->
            val batchId = request.arguments["batch_id"]?.jsonPrimitive?.content
            when (val r = engine.purgeTrash(workspaceOf(request), batchId)) {
                is AppResult.Success -> PluginToolOutput(true, "已永久删除 ${r.data.purgedBatches} 个批次，释放 ${fmt(r.data.releasedBytes)}")
                is AppResult.Failure -> PluginToolOutput(false, "清空失败：${r.error.message}")
            }
        },
    ),
)

private fun workspaceOnlySchema(): JsonObject = pluginObjectSchema(
    required = emptyList(),
    properties = mapOf("workspace" to pluginStringProperty("工作区名称；省略时使用当前会话工作区")),
)

private fun batchSchema(required: Boolean): JsonObject = pluginObjectSchema(
    required = if (required) listOf("batch_id") else emptyList(),
    properties = mapOf(
        "workspace" to pluginStringProperty("工作区名称；省略时使用当前会话工作区"),
        "batch_id" to pluginStringProperty("回收站批次 ID（trash-list 或 apply 返回）"),
    ),
)

private fun workspaceOf(request: PluginToolRequest): String =
    request.arguments["workspace"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: request.workspace

private fun stringList(arguments: JsonObject, key: String): List<String> = when (val value = arguments[key]) {
    is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
    is JsonPrimitive -> value.content.split(',').map(String::trim).filter(String::isNotBlank)
    else -> emptyList()
}

private fun renderPlan(plan: WorkspaceCleanupPlan): String = buildString {
    appendLine("plan_id：${plan.planId} （工作区 ${plan.workspace}）")
    appendLine("低风险 ${fmt(plan.lowRiskBytes)} · 推荐 ${fmt(plan.recommendedBytes)} · 待逐项确认 ${fmt(plan.reviewOnlyBytes)} · 受保护 ${fmt(plan.protectedBytes)}")
    appendLine("未登记文件 ${plan.unregisteredCount} 个（${fmt(plan.unregisteredBytes)}）默认保留，不进入自动清理")
    plan.warnings.forEach { appendLine("⚠ $it") }
    val actionable = plan.items.filter { it.tier != WorkspaceCleanupTier.PROTECTED }
    if (actionable.isEmpty()) {
        appendLine("没有可清理文件。")
        return@buildString
    }
    appendLine("可清理明细（路径 | 分级 | 体积 | 分类 | 来源 | 建议方式 | 说明）：")
    actionable.take(MAX_PLAN_ITEMS).forEach { item ->
        append("- ").append(item.relativePath).append(" | ").append(item.tier.name).append(" | ").append(fmt(item.sizeBytes))
        append(" | ").append(item.category.name)
        append(" | ").append(listOfNotNull(item.originTool, item.sessionId?.take(12)).joinToString("@").ifBlank { "-" })
        append(" | ").append(item.recommendedMode.name)
        append(" | ").append(listOf(item.purpose, item.recoveryHint).filter(String::isNotBlank).joinToString("；").ifBlank { "-" })
        appendLine()
    }
    if (actionable.size > MAX_PLAN_ITEMS) appendLine("…另有 ${actionable.size - MAX_PLAN_ITEMS} 项未列出")
}

private fun fmt(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}
