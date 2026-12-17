package top.wkbin.taixu.harness

import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.datastore.McpToolPolicyMap
import top.wkbin.taixu.core.datastore.McpToolPolicyPreferences
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.McpToolInfo
import top.wkbin.taixu.harness.bot.BotCapabilityScope
import top.wkbin.taixu.harness.events.CapabilityEventWriter
import top.wkbin.taixu.harness.mcp.McpManager
import top.wkbin.taixu.harness.mcp.filterEnabledBy

/**
 * @ 提及 → MCP 工具挂载解析。
 *
 * 挂载集合按会话累计并稳定排序：一次提及后整个会话保持同一批 schema，避免每轮
 * tools 数组抖动击穿前缀缓存；新提及只在当轮改变一次。只读缓存，不启动进程；
 * 尚未发现的服务器仍可走 use_capability 代理，由模型 inspect 后调用。
 */
class McpToolMountResolver(
    private val mcpManager: McpManager,
    private val repository: McpServerRepository,
    private val policies: McpToolPolicyPreferences,
    private val capabilityWriter: CapabilityEventWriter,
    /** Bot 级能力白名单：null = 不限制；设置后仅白名单内服务可被该会话挂载。 */
    private val capabilityScope: BotCapabilityScope? = null,
) {
    private val sessionLock = Any()
    private val sessionMounted = object : LinkedHashMap<String, List<McpToolInfo>>(MAX_TRACKED_SESSIONS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<McpToolInfo>>?): Boolean =
            size > MAX_TRACKED_SESSIONS
    }

    fun clearSession(sessionId: String) {
        if (sessionId.isBlank()) return
        synchronized(sessionLock) { sessionMounted.remove(sessionId) }
    }

    suspend fun resolve(sessionId: String, messages: List<HarnessMessage>, model: ModelConfig): ModelConfig {
        val userMessages = messages.filterIsInstance<UserMessage>()
        val latest = userMessages.lastOrNull() ?: return model
        val servers = runCatching { repository.servers.first() }.getOrDefault(emptyList())
        val allowed = capabilityScope?.allowedMcpServers(sessionId)
        val scoped = if (allowed == null) servers else servers.filter {
            it.id.lowercase() in allowed || it.name.lowercase() in allowed
        }
        val knownNames = servers.flatMap { listOf(it.id, it.name) }
        val latestMentions = MentionExtractor.parse(latest.text, knownNames)
        val mentioned = userMessages.flatMap { MentionExtractor.parse(it.text, knownNames) }.toSet()
        val catalog = capabilityScope?.catalogMcpServers(sessionId).orEmpty()
        val packMounted = capabilityScope?.mountedCatalogPacks(sessionId).orEmpty()
        val candidates = scoped.filter { server ->
            val key = server.id.lowercase()
            val nameKey = server.name.lowercase()
            if (!server.isEnabled) return@filter false
            if (key in packMounted || nameKey in packMounted) return@filter true
            if (key in catalog || nameKey in catalog) return@filter false
            mentioned.isNotEmpty() && (key in mentioned || nameKey in mentioned)
        }
        val toolsByServer = candidates.associate { server ->
            server.id to mcpManager.cachedToolsOf(server.id)
        }
        val allowedTools = candidates.associate { it.id to capabilityScope?.allowedMcpTools(sessionId, it.id) }
        val selected = selectMountedTools(candidates, policies.snapshot(), toolsByServer, allowedTools)
        val mounted = if (sessionId.isBlank()) {
            selected
        } else {
            synchronized(sessionLock) {
                val merged = mergeSessionMountedTools(sessionMounted[sessionId].orEmpty(), selected)
                if (merged.isNotEmpty()) sessionMounted[sessionId] = merged else sessionMounted.remove(sessionId)
                merged
            }
        }
        val mountedModel = model.copy(
            dynamicMcpTools = mounted,
            fallbackCandidates = model.fallbackCandidates.map { it.copy(dynamicMcpTools = mounted) },
        )
        capabilityWriter.writeIfMentioned(sessionId, latest.id, latestMentions, mountedModel)
        return mountedModel
    }
}

/**
 * 会话内工具目录前缀保序合并：
 * - 按最新白名单/启用状态过滤旧挂载集合，确保 Bot 权限撤销或服务禁用后不再暴露已撤销工具；
 * - 对仍然有效的工具保持原有前缀顺序并更新为最新 Schema（维持前缀缓存稳定），新增工具追加至末尾。
 */
internal fun mergeSessionMountedTools(
    previous: List<McpToolInfo>,
    candidate: List<McpToolInfo>,
): List<McpToolInfo> {
    if (candidate.isEmpty()) return emptyList()
    if (previous.isEmpty()) return candidate
    val candidateByKey = candidate.associateBy { it.serverId to it.name }
    val merged = previous.mapNotNull { candidateByKey[it.serverId to it.name] }.toMutableList()
    val seen = merged.mapTo(HashSet()) { it.serverId to it.name }
    for (tool in candidate) {
        if (merged.size >= MAX_TOTAL_TOOLS) break
        if (seen.add(tool.serverId to tool.name)) {
            merged += tool
        }
    }
    return merged
}

/** 纯选择逻辑：服务器与工具都按名称稳定排序，先按工具策略过滤，再套用挂载上限。 */
internal fun selectMountedTools(
    servers: List<McpServerConfig>,
    policies: McpToolPolicyMap,
    toolsByServer: Map<String, List<McpToolInfo>>,
    allowedToolsByServer: Map<String, Set<String>?> = emptyMap(),
): List<McpToolInfo> {
    val mounted = mutableListOf<McpToolInfo>()
    loop@ for (server in servers.sortedBy { it.id }.take(MAX_MOUNTED_SERVERS)) {
        val tools = toolsByServer[server.id].orEmpty()
            .filterEnabledBy(policies[server.id])
            .filter { allowedToolsByServer[server.id]?.contains(it.name) != false }
            .sortedBy { it.name }
            .take(MAX_TOOLS_PER_SERVER)
        for (tool in tools) {
            if (mounted.size >= MAX_TOTAL_TOOLS) break@loop
            if (mounted.none { it.serverId == tool.serverId && it.name == tool.name }) mounted += tool
        }
    }
    return mounted
}

private const val MAX_TRACKED_SESSIONS = 64
private const val MAX_MOUNTED_SERVERS = 3
private const val MAX_TOOLS_PER_SERVER = 24
private const val MAX_TOTAL_TOOLS = 48
