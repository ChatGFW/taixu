package top.wkbin.taixu.harness

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.model.BuiltinMcpPresets
import top.wkbin.taixu.core.model.McpToolAnnotations
import top.wkbin.taixu.core.model.McpToolInfo
import top.wkbin.taixu.harness.approval.AnnotationEscalation
import top.wkbin.taixu.harness.approval.TrustedToolRiskPolicy
import top.wkbin.taixu.harness.directory.HostCapabilityDirectory
import top.wkbin.taixu.harness.mcp.McpToolApiName
import top.wkbin.taixu.harness.text.HashlineEditArgs

data class ApprovalDecision(
    val required: Boolean,
    val riskLevel: String = "low",
    val reason: String = "",
    val summary: String = "",
)

/** Host-side policy. The model prompt is deliberately not part of this decision. */
class ApprovalPolicyEngine(
    private val pathResolver: HarnessPathResolver,
) {
    fun decide(
        mode: ApprovalMode,
        tool: HarnessTool,
        args: JsonObject,
        workspace: String,
        rawToolName: String? = null,
        annotations: McpToolAnnotations? = null,
    ): ApprovalDecision {
        // 宿主特权命令作用于真实 Android 系统。只读操作始终放行；
        // 完全访问 = 用户显式授权一切宿主操作（含 exec / 卸载应用），全部自动放行；
        // ASSISTED 下 GUI 感知/触控（screen_* / app_launch）自动放行——否则工作流智能体节点
        // 会卡在 Harness 审批且工作流 UI 不展示该审批；危险变更（settings/package/exec）仍需确认。
        // REQUEST 模式对所有可变宿主操作仍要求确认。
        if (tool == HarnessTool.HOST) {
            val action = args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase()
            val rule = TrustedToolRiskPolicy.host(action)
            if (rule.readOnly) return ApprovalDecision(false)
            if (mode == ApprovalMode.FULL_ACCESS) return ApprovalDecision(false)
            if (mode == ApprovalMode.ASSISTED && rule.assistedAuto) return ApprovalDecision(false)
            return ApprovalDecision(
                required = true,
                riskLevel = rule.level,
                reason = rule.reason,
                summary = summarize(tool, args),
            )
        }
        if (mode == ApprovalMode.FULL_ACCESS) return ApprovalDecision(false)
        // list/inspect/decline 是元操作；script 仅编排，实际调用逐条重入策略入口。
        if (tool == HarnessTool.MCP && rawToolName == "use_capability" &&
            args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() in setOf("list", "inspect", "decline", "script")
        ) {
            return ApprovalDecision(false)
        }
        // use_capability(call, server="host")：低频宿主/虚拟屏能力经目录按需发现后由此进入，
        // 展平为等价 host 参数后复用与直接 host 调用完全一致的风险矩阵。
        if (tool == HarnessTool.MCP && HostCapabilityDirectory.isCapabilityCall(args, rawToolName)) {
            return decide(mode, HarnessTool.HOST, HostCapabilityDirectory.flattenToHostArgs(args), workspace)
        }
        // 内置浏览器 MCP 工具按风险矩阵细化审批：只读（LOW）工具在任何模式下免审。
        if (tool == HarnessTool.MCP && mcpBrowserRisk(effectiveMcpToolName(tool, args, rawToolName)) == "low") {
            return ApprovalDecision(false)
        }
        if (tool == HarnessTool.READ || tool == HarnessTool.MEMORY || tool == HarnessTool.PLAN ||
            tool == HarnessTool.SCRATCHPAD || tool == HarnessTool.HISTORY_SEARCH || tool == HarnessTool.HISTORY_READ ||
            tool == HarnessTool.LOAD_RULE || tool == HarnessTool.LOAD_SKILL || tool == HarnessTool.COMPRESS ||
            tool == HarnessTool.ASK_USER || tool == HarnessTool.RENDER_SURFACE || tool == HarnessTool.SEARCH_WEB
        ) {
            return ApprovalDecision(false)
        }
        if (tool == HarnessTool.SUBAGENT) return ApprovalDecision(false)
        if (tool == HarnessTool.BUILD_SCRIPT && args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() in setOf("list", "get")) {
            return ApprovalDecision(false)
        }
        if (tool == HarnessTool.PROCESS && processAction(args) in setOf("status", "logs", "list")) {
            return ApprovalDecision(false)
        }

        val summary = summarize(tool, args, rawToolName)
        val fileTarget = when (tool) {
            HarnessTool.DOWNLOAD -> args["destination"]
            HarnessTool.WRITE, HarnessTool.EDIT -> args["path"]
            else -> null
        }
        if (fileTarget != null && ShellApprovalEvaluator.isProtectedHookConfigPath(fileTarget.jsonPrimitive.content)) {
            return ApprovalDecision(true, "critical", "修改工作区自动化 Hook 配置须经人工确认。", summary)
        }
        val decision = when (tool) {
            HarnessTool.WRITE, HarnessTool.EDIT -> {
                val path = args["path"]?.jsonPrimitive?.content.orEmpty()
                val targetWorkspace = if (mode == ApprovalMode.REQUEST) workspace.ifBlank { "/workspace" } else workspace
                if (isWithinWorkspace(path, targetWorkspace)) {
                    ApprovalDecision(false)
                } else {
                    ApprovalDecision(true, "high", "写入目标不在当前工作区内，可能影响工作区之外的文件。", summary)
                }
            }
            HarnessTool.BASE -> {
                val command = args["command"]?.jsonPrimitive?.content.orEmpty()
                if (ShellApprovalEvaluator.isRoutineCommand(command)) ApprovalDecision(false)
                else ApprovalDecision(
                    true,
                    if (ShellApprovalEvaluator.isDestructiveCommand(command)) "critical" else "high",
                    ShellApprovalEvaluator.reasonForCommand(command),
                    summary,
                )
            }
            HarnessTool.PROCESS -> when (processAction(args)) {
                "start" -> {
                    val command = args["command"]?.jsonPrimitive?.content.orEmpty()
                    if (ShellApprovalEvaluator.isRoutineCommand(command)) ApprovalDecision(false)
                    else ApprovalDecision(
                        true,
                        if (ShellApprovalEvaluator.isDestructiveCommand(command)) "critical" else "high",
                        ShellApprovalEvaluator.reasonForCommand(command),
                        summary,
                    )
                }
                "stop" -> ApprovalDecision(true, "high", "停止操作会终止一个由 TaiXu 托管的后台进程。", summary)
                else -> ApprovalDecision(false)
            }
            HarnessTool.DOWNLOAD -> ApprovalDecision(true, "high", "下载会访问外部网络并写入工作区文件。", summary)
            HarnessTool.BUILD_SCRIPT -> ApprovalDecision(true, "normal", "操作将修改构建脚本或项目挂载关系。", summary)
            HarnessTool.HOST -> error("HOST 已在审批策略入口处理")
            HarnessTool.MCP -> AnnotationEscalation.escalate(
                mcpBrowserRule(effectiveMcpToolName(tool, args, rawToolName))?.let {
                    ApprovalDecision(true, it.level, it.reason, summary)
                } ?: ApprovalDecision(true, "high", "MCP 工具可能访问外部服务或产生工作区之外的副作用。", summary),
                annotations,
            )
            HarnessTool.READ, HarnessTool.MEMORY, HarnessTool.PLAN, HarnessTool.SCRATCHPAD,
            HarnessTool.HISTORY_SEARCH, HarnessTool.HISTORY_READ, HarnessTool.SUBAGENT, HarnessTool.LOAD_RULE,
            HarnessTool.LOAD_SKILL, HarnessTool.COMPRESS, HarnessTool.RENDER_SURFACE, HarnessTool.SEARCH_WEB,
            HarnessTool.FETCH_URL, HarnessTool.ASK_USER -> ApprovalDecision(false)
        }
        return if (mode == ApprovalMode.REQUEST && !decision.required) ApprovalDecision(true, "normal", "当前权限模式要求先获得批准。", summary) else decision
    }

    /**
     * PLAN（只读规划）门禁：返回非 null 表示该调用在只读模式下被宿主硬拒绝，
     * 直接以失败结果回执给模型，**不进入审批队列**。
     */
    fun planBlock(
        tool: HarnessTool,
        args: JsonObject,
        rawToolName: String? = null,
    ): String? = when (tool) {
        HarnessTool.READ, HarnessTool.MEMORY, HarnessTool.PLAN, HarnessTool.SCRATCHPAD,
        HarnessTool.HISTORY_SEARCH, HarnessTool.HISTORY_READ, HarnessTool.LOAD_RULE,
        HarnessTool.LOAD_SKILL, HarnessTool.COMPRESS, HarnessTool.ASK_USER, HarnessTool.SEARCH_WEB -> null
        HarnessTool.FETCH_URL -> {
            val hasUrl = args["url"]?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.content?.isNotBlank() == true
            val hasDocId = args["document_id"]?.let { it as? kotlinx.serialization.json.JsonPrimitive }?.content?.isNotBlank() == true
            if (!hasUrl && hasDocId) null else "fetch_url 会访问外部网络，只读规划模式下不可用。"
        }
        HarnessTool.BASE -> if (ShellApprovalEvaluator.isReadOnlyCommand(args["command"]?.jsonPrimitive?.content.orEmpty())) {
            null
        } else {
            "base 命令不是只读检索：只读规划模式仅允许 ls / cat / rg / grep / find / sed -n / git status 等查看类命令，不允许安装、构建、测试或写文件。"
        }
        HarnessTool.PROCESS -> if (processAction(args) in setOf("status", "logs", "list")) {
            null
        } else {
            "process 仅允许查看（status / logs / list），不允许启动或停止进程。"
        }
        HarnessTool.HOST -> {
            val action = args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase()
            if (action in HostCapabilityDirectory.READ_ONLY_ACTIONS) {
                null
            } else {
                "宿主操作仅允许只读查询（status / settings_get / package_list / app_list / logcat / device_status / notifications_inbox / reminder_list / screen_observe），不允许改动真实 Android 系统。"
            }
        }
        HarnessTool.MCP -> when {
            rawToolName == "use_capability" && args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() == "script" -> null
            HostCapabilityDirectory.isCapabilityCall(args, rawToolName) ->
                planBlock(HarnessTool.HOST, HostCapabilityDirectory.flattenToHostArgs(args))
            isReadOnlyMcpCall(args, rawToolName) -> null
            else -> "MCP 仅允许只读能力查询（use_capability 的 list / inspect / decline）与低风险浏览器只读工具。"
        }
        HarnessTool.BUILD_SCRIPT -> if (args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() in setOf("list", "get")) {
            null
        } else {
            "build_script 仅允许查看（list / get），不允许创建、绑定或删除脚本。"
        }
        else -> "该工具会写入文件、访问外部网络或改变状态，只读规划模式下不可用。"
    }

    private fun isReadOnlyMcpCall(args: JsonObject, rawToolName: String?): Boolean {
        if (rawToolName == "use_capability" &&
            args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() in setOf("list", "inspect", "decline")
        ) {
            return true
        }
        return mcpBrowserRisk(effectiveMcpToolName(HarnessTool.MCP, args, rawToolName)) == "low"
    }

    fun createRequest(
        sessionId: String,
        toolCall: ToolCall,
        workspace: String,
        decision: ApprovalDecision,
        operationId: String? = null,
    ): AgentApprovalRequestEntity {
        val now = System.currentTimeMillis()
        return AgentApprovalRequestEntity(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            toolCallId = toolCall.id,
            toolName = toolCall.rawToolName ?: toolCall.tool.name.lowercase(),
            argumentsJson = toolCall.args.toString(),
            workspace = workspace,
            riskLevel = decision.riskLevel,
            reason = decision.reason,
            summary = decision.summary,
            createdAt = now,
            operationId = operationId,
            argsHash = argsHash(toolCall.args.toString()),
            expiresAt = now + APPROVAL_TTL_MS,
        )
    }

    companion object {
        const val APPROVAL_TTL_MS: Long = 10 * 60 * 1000L

        fun argsHash(argumentsJson: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(argumentsJson.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    private fun summarize(tool: HarnessTool, args: JsonObject, rawToolName: String? = null): String = when (tool) {
        HarnessTool.WRITE, HarnessTool.EDIT -> HashlineEditArgs.fileMutationSummary(tool.name, args)
        HarnessTool.BASE -> args["command"]?.jsonPrimitive?.content.orEmpty().lineSequence().firstOrNull().orEmpty()
        HarnessTool.PROCESS -> "process ${processAction(args)} ${args["id"]?.jsonPrimitive?.content.orEmpty()}".trim()
        HarnessTool.DOWNLOAD -> "download ${args["destination"]?.jsonPrimitive?.content.orEmpty()}"
        HarnessTool.SEARCH_WEB -> "search_web ${args["query"]?.jsonPrimitive?.content.orEmpty()}"
        HarnessTool.FETCH_URL -> "fetch_url ${(args["url"] ?: args["document_id"])?.jsonPrimitive?.content.orEmpty()}"
        HarnessTool.HOST -> "host ${args["action"]?.jsonPrimitive?.content.orEmpty()} ${args["command"]?.jsonPrimitive?.content.orEmpty().lineSequence().firstOrNull().orEmpty()}".trim()
        HarnessTool.MCP -> {
            if (rawToolName == "use_capability") {
                val server = args["server"]?.jsonPrimitive?.content.orEmpty()
                val inner = args["tool"]?.jsonPrimitive?.content.orEmpty()
                if (inner.isNotBlank()) "MCP $server.$inner"
                else "MCP ${args["action"]?.jsonPrimitive?.content ?: "能力查询"}"
            } else {
                val toolName = rawToolName?.substringAfter("__")?.substringAfter("__")?.substringBefore("__")
                    ?: args["name"]?.jsonPrimitive?.content
                "MCP ${toolName ?: "工具调用"}"
            }
        }
        HarnessTool.BUILD_SCRIPT -> "build_script ${args["action"]?.jsonPrimitive?.content.orEmpty()} ${args["name"]?.jsonPrimitive?.content.orEmpty()}".trim()
        else -> tool.name.lowercase()
    }

    private fun effectiveMcpToolName(tool: HarnessTool, args: JsonObject, rawToolName: String?): String? {
        if (tool != HarnessTool.MCP) return null
        if (rawToolName == "use_capability") {
            if (args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase() != "call") return null
            val server = args["server"]?.jsonPrimitive?.content.orEmpty().trim()
            val inner = args["tool"]?.jsonPrimitive?.content.orEmpty().trim()
            if (server.isBlank() || inner.isBlank()) return null
            return "mcp__${server}__${inner}"
        }
        return rawToolName
    }

    private fun mcpBrowserRisk(rawToolName: String?): String? = mcpBrowserRule(rawToolName)?.level

    private fun mcpBrowserRule(rawToolName: String?): TrustedToolRiskPolicy.Rule? {
        if (rawToolName == null) return null
        val name = rawToolName.substringAfter("__").substringAfter("__").substringBefore("__")
        val tool = McpToolInfo(BuiltinMcpPresets.BROWSER_BUILTIN_ID, "browser", name, "")
        return if (McpToolApiName.matches(tool, rawToolName)) TrustedToolRiskPolicy.browserRules[name] else null
    }

    private fun processAction(args: JsonObject): String =
        args["action"]?.jsonPrimitive?.content.orEmpty().trim().lowercase()

    private fun isWithinWorkspace(path: String, workspace: String): Boolean =
        pathResolver.isWithinWorkspace(path, workspace)
}
