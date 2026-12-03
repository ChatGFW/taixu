package top.wkbin.taixu.harness.mcp.server

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 可挂载到 [McpToolDispatcher] 的工具来源。
 *
 * 内置浏览器工具由 dispatcher 直接持有 [top.wkbin.taixu.runtime.browser.tools.BrowserMcpTools]；
 * 其余来源（如被控端的 Harness 工具）以本接口聚合，避免 dispatcher 反向依赖 harness 执行层。
 *
 * [listTools] 返回 MCP `tools/list` 的元素形状（name / description / inputSchema …），
 * [callTool] 返回 MCP `tools/call` 的 result 形状（content / isError）。
 */
interface McpToolProvider {
    fun listTools(): List<JsonObject>

    suspend fun callTool(name: String, args: JsonObject): JsonObject

    /**
     * 工具是否属于本来源——必须独立于 [listTools] 的能力门控：
     * 被开关禁用的写工具仍应被本来源认领并返回明确的拒绝原因，
     * 而不是落到浏览器工具分支报「未知浏览器工具」。
     */
    fun owns(toolName: String): Boolean =
        listTools().any { (it["name"] as? JsonPrimitive)?.content == toolName }
}
