package top.wkbin.taixu.harness.directory

import top.wkbin.taixu.core.model.McpConnectionState
import top.wkbin.taixu.core.model.McpToolInfo
import top.wkbin.taixu.harness.bot.BotCapabilityScope
import top.wkbin.taixu.harness.core.CapabilitySearchRanker
import top.wkbin.taixu.harness.core.McpDegradedServerEntry
import top.wkbin.taixu.harness.core.McpLifecycleDiagnostics
import top.wkbin.taixu.harness.core.SearchableCapabilityItem
import top.wkbin.taixu.harness.mcp.EnabledServerSummary
import top.wkbin.taixu.harness.mcp.McpManager
import top.wkbin.taixu.harness.mcp.McpToolCallPolicy
import top.wkbin.taixu.harness.plugins.HarnessPluginRegistry

internal object CapabilityDiscoverySearch {

    suspend fun searchAcrossDomains(
        query: String,
        maxResults: Int,
        sessionId: String,
        summaries: List<EnabledServerSummary>,
        mcpManager: McpManager?,
        plugins: HarnessPluginRegistry?,
        toolPolicy: McpToolCallPolicy?,
        capabilityScope: BotCapabilityScope?,
    ): String {
        val candidates = ArrayList<SearchableCapabilityItem<String>>()

        // 1. Host deferred actions
        HostCapabilityDirectory.DEFERRED_ACTIONS
            .filter { !HostCapabilityDirectory.isHidden(it.name) }
            .forEach { action ->
                candidates += SearchableCapabilityItem(
                    serverId = HostCapabilityDirectory.SERVER_ID,
                    name = action.name,
                    description = action.description,
                    payload = "参数: ${action.params.joinToString(", ").ifEmpty { "无" }}",
                )
            }

        // 2. Compiled/packaged HarnessPlugin tools
        plugins?.searchableTools()?.forEach { (server, name, description) ->
            candidates += SearchableCapabilityItem(
                serverId = server,
                name = name,
                description = description,
                payload = "用 inspect(server=\"$server\") 查看详细参数",
            )
        }

        // 3. Cached MCP tools from allowed enabled servers (never wakes sleeping servers)
        for (summary in summaries) {
            val cached = mcpManager?.cachedToolsOf(summary.id).orEmpty()
            val enabled = (toolPolicy?.filterEnabled(summary.id, cached) ?: cached).filter {
                capabilityScope?.allowsTool(sessionId, summary.id, it.name) != false
            }
            for (tool in enabled) {
                candidates += SearchableCapabilityItem(
                    serverId = summary.id,
                    name = tool.name,
                    description = tool.description,
                    payload = if (tool.parametersJson.isNotBlank() && tool.parametersJson != "{}") {
                        "参数 Schema: ${tool.parametersJson.take(360)}"
                    } else {
                        "无必填参数或用 inspect 查看"
                    },
                )
            }
        }

        val hits = CapabilitySearchRanker.search(query, candidates, maxResults)
        val uncachedServers = summaries.filter { it.cachedToolCount == 0 }.map { it.id }
        if (hits.isEmpty()) {
            return buildString {
                append("未在已缓存能力目录中检索到匹配「$query」的工具。")
                if (uncachedServers.isNotEmpty()) {
                    append("\n提示：以下已启用 MCP 服务尚未缓存工具目录：${uncachedServers.joinToString(", ")}，可对其执行 inspect 按需发现。")
                }
            }
        }
        return buildString {
            appendLine("能力检索「$query」命中 ${hits.size} 项（可直接 inspect 或 call）：")
            for (hit in hits) {
                append("- server=\"").append(hit.serverId).append("\" tool=\"").append(hit.name).append("\"：")
                appendLine(hit.description.trim().take(200))
                append("  ").appendLine(hit.payload)
            }
            if (uncachedServers.isNotEmpty()) {
                append("注：未连接缓存的 MCP 服务（${uncachedServers.joinToString(", ")}）未参与本地检索，需要时可直接 inspect。")
            }
        }.trimEnd()
    }

    fun filterInspectTools(
        tools: List<McpToolInfo>,
        query: String?,
        maxResults: Int,
    ): List<McpToolInfo> {
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) return tools
        val items = tools.map {
            SearchableCapabilityItem(serverId = it.serverId, name = it.name, description = it.description, payload = it)
        }
        return CapabilitySearchRanker.search(q, items, maxResults).map { it.payload }
    }

    fun buildDegradedBanner(
        summaries: List<EnabledServerSummary>,
        mcpManager: McpManager?,
    ): String? {
        val degraded = summaries.filter { it.processState == McpConnectionState.OFFLINE }.map { summary ->
            val rawErr = mcpManager?.getLastError(summary.id)
            McpDegradedServerEntry(
                serverId = summary.id,
                serverName = summary.name,
                diagnosis = McpLifecycleDiagnostics.diagnoseError(rawErr),
                rawError = rawErr,
            )
        }
        if (degraded.isEmpty()) return null
        val healthyCount = (summaries.size - degraded.size).coerceAtLeast(0)
        return McpLifecycleDiagnostics.renderDegradedBanner(healthyCount, degraded)
    }
}
