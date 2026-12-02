package top.wkbin.taixu.harness.core

/**
 * Structured MCP lifecycle phase attribution & degraded-mode reporting
 * inspired by claw-code's `mcp_lifecycle_hardened.rs` and `plugin_lifecycle.rs`.
 */
enum class McpLifecyclePhase(val wireName: String) {
    CONFIG_VALIDATION("config_validation"),
    INSTALL_PREFLIGHT("install_preflight"),
    OAUTH_AUTHENTICATION("oauth_authentication"),
    COOLDOWN_BACKOFF("cooldown_backoff"),
    SPAWN_CONNECT("spawn_connect"),
    INITIALIZE_HANDSHAKE("initialize_handshake"),
    TOOL_DISCOVERY("tool_discovery"),
    INVOCATION("invocation"),
}

data class McpFailureDiagnosis(
    val phase: McpLifecyclePhase,
    val recoverable: Boolean,
    val actionKind: String,
    val guidance: String,
)

data class McpDegradedServerEntry(
    val serverId: String,
    val serverName: String,
    val diagnosis: McpFailureDiagnosis,
    val rawError: String?,
)

object McpLifecycleDiagnostics {

    fun diagnoseError(rawError: String?): McpFailureDiagnosis {
        val text = rawError.orEmpty().lowercase()
        return when {
            "退避中" in text || "cooldown" in text || "后自动重试" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.COOLDOWN_BACKOFF,
                recoverable = true,
                actionKind = "wait_mcp_cooldown",
                guidance = "目标 MCP 服务正处于连续失败退避窗口；在冷却结束前切勿密集重试，先改用其他能力或稍后再试。",
            )
            "oauth" in text || "401" in text || "403" in text || "unauthorized" in text || "未授权" in text || "授权" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.OAUTH_AUTHENTICATION,
                recoverable = false,
                actionKind = "mcp_reauth_required",
                guidance = "MCP 服务鉴权未通过或令牌已过期；不要重复调用同一工具，请提示用户到「设置 → MCP」完成授权或检查请求头。",
            )
            "未安装" in text || "install" in text || "probe" in text || "不存在" in text && "命令" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.INSTALL_PREFLIGHT,
                recoverable = false,
                actionKind = "mcp_install_missing",
                guidance = "MCP 服务运行时包尚未就绪或已卸载；请改用内置工具或提示用户在 MCP 设置中安装该服务。",
            )
            "initialize" in text || "握手" in text || "protocol" in text || "json-rpc" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.INITIALIZE_HANDSHAKE,
                recoverable = true,
                actionKind = "mcp_handshake_failed",
                guidance = "MCP 协议 initialize 握手失败；可能是服务端输出污染了 stdout 或版本不兼容，请检查服务配置或改用备选方案。",
            )
            "工具发现超时" in text || "discover" in text || "tools/list" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.TOOL_DISCOVERY,
                recoverable = true,
                actionKind = "mcp_discovery_timeout",
                guidance = "MCP 工具发现阶段超时；沙箱或远端连接可能繁忙，建议稍后重试一次或降级使用现有内置能力。",
            )
            "配置" in text || "解密失败" in text || "url" in text && "非法" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.CONFIG_VALIDATION,
                recoverable = false,
                actionKind = "mcp_config_invalid",
                guidance = "MCP 服务配置或凭据校验失败；无法通过重试恢复，请提示用户在设置中修正配置。",
            )
            "eof" in text || "broken pipe" in text || "connection refused" in text || "进程已退出" in text || "启动失败" in text -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.SPAWN_CONNECT,
                recoverable = true,
                actionKind = "mcp_spawn_connect_failed",
                guidance = "MCP 服务连接或子进程启动中断；可核验执行环境状态后尝试重新调用一次，连续失败则放弃该服务。",
            )
            else -> McpFailureDiagnosis(
                phase = McpLifecyclePhase.INVOCATION,
                recoverable = true,
                actionKind = "mcp_invocation_failed",
                guidance = "MCP 工具调用在执行阶段失败；请核对 inspect 参数契约与错误信息，修正参数后再决定是否继续。",
            )
        }
    }

    fun renderDegradedBanner(
        healthyCount: Int,
        degraded: List<McpDegradedServerEntry>,
    ): String? {
        if (degraded.isEmpty()) return null
        return buildString {
            append("[MCP 降级状态报告：").append(healthyCount).append(" 个服务就绪，")
            append(degraded.size).append(" 个服务异常]")
            for (entry in degraded) {
                append("\n- ").append(entry.serverId)
                append(" (phase=").append(entry.diagnosis.phase.wireName)
                append(", recoverable=").append(entry.diagnosis.recoverable).append("): ")
                append(entry.rawError?.take(120) ?: entry.diagnosis.guidance)
            }
        }
    }
}
