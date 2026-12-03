package top.wkbin.taixu.harness.plugins

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.BotInboxSource
import top.wkbin.taixu.harness.bot.BotCapabilityScope
import top.wkbin.taixu.harness.bot.inbox.BotInboxProjection
import top.wkbin.taixu.harness.mcp.McpManager

/**
 * 借鉴 DS-Bot 的能力包按需装卸与无明文密钥请求卡：
 * - `use-pack` / `drop-pack`：将处于清单（Catalog）档位的 MCP 能力包按会话挂载或卸载，避免常驻消耗上下文；
 * - `request-secret` / `list-secrets`：向用户发起安全填卡请求，凭据经环境变量 `$TAIXU_SECRET_<NAME>` 注入，模型永不可见明文。
 */
internal fun botCapabilityAndSecretTools(
    botRepository: PersonaBotRepository,
    capabilityScope: BotCapabilityScope?,
    mcpManager: McpManager?,
    secretRepository: BotSecretRepository?,
    inbox: BotInboxProjection?,
): List<PluginTool> {
    val packSchema = pluginObjectSchema(
        required = listOf("pack"),
        properties = mapOf(
            "pack" to pluginStringProperty("要挂载或卸载的 MCP 能力包 ID（来自能力清单）"),
        ),
    )
    val secretReqSchema = pluginObjectSchema(
        required = listOf("name", "purpose"),
        properties = mapOf(
            "name" to pluginStringProperty("大写环境变量后缀名，如 GITHUB_TOKEN（自动注入为 TAIXU_SECRET_GITHUB_TOKEN）"),
            "purpose" to pluginStringProperty("向用户说明该凭据的用途与使用范围"),
            "only_this_bot" to pluginBooleanProperty("是否仅授权当前 Bot 使用（隐私 Bot 强制为 true）"),
        ),
    )
    return listOf(
        PluginTool(
            id = "use-pack",
            description = "将清单（Catalog）中的 MCP 能力包挂载到当前会话，使其工具在下轮可用。",
            schema = packSchema,
        ) { request ->
            val scope = capabilityScope ?: return@PluginTool PluginToolOutput(false, "能力作用域未初始化")
            val pack = request.arguments["pack"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (pack.isEmpty()) return@PluginTool PluginToolOutput(false, "请提供 pack 名称")
            val allowed = scope.allowedMcpServers(request.sessionId)
            if (allowed != null && pack.lowercase() !in allowed) {
                return@PluginTool PluginToolOutput(false, "当前 Bot 未获授权使用能力包「$pack」")
            }
            scope.mountCatalogPack(request.sessionId, pack)
            val cached = mcpManager?.cachedToolsOf(pack).orEmpty().ifEmpty {
                runCatching { mcpManager?.discoverServerTools(pack).orEmpty() }.getOrDefault(emptyList())
            }
            val names = cached.map { it.name }.take(24)
            val suffix = if (names.isEmpty()) "（可继续用 use_capability call 调用）" else "，工具：${names.joinToString(", ")}"
            PluginToolOutput(true, "✅ 已在当前会话挂载能力包「$pack」$suffix")
        },
        PluginTool(
            id = "drop-pack",
            description = "从当前会话卸载先前通过 use-pack 挂载的能力包，释放上下文预算。",
            schema = packSchema,
        ) { request ->
            val scope = capabilityScope ?: return@PluginTool PluginToolOutput(false, "能力作用域未初始化")
            val pack = request.arguments["pack"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (pack.isEmpty()) return@PluginTool PluginToolOutput(false, "请提供 pack 名称")
            scope.unmountCatalogPack(request.sessionId, pack)
            PluginToolOutput(true, "✅ 已从当前会话卸载能力包「$pack」")
        },
        PluginTool(
            id = "request-secret",
            description = "当任务需要第三方 API Key / Token / 口令时，向用户发出安全密钥填写请求卡。严禁在普通消息中索取明文密码。",
            schema = secretReqSchema,
        ) { request ->
            val secrets = secretRepository ?: return@PluginTool PluginToolOutput(false, "密钥服务未启用")
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可发起密钥请求")
            val rawName = request.arguments["name"]?.jsonPrimitive?.content.orEmpty()
            val purpose = request.arguments["purpose"]?.jsonPrimitive?.content.orEmpty()
            val privateOnly = caller.isPrivate || (request.arguments["only_this_bot"]?.jsonPrimitive?.booleanOrNull == true)
            runCatching {
                secrets.requestSecret(
                    name = rawName,
                    purpose = purpose,
                    requestedByBotId = caller.id,
                    privateOnly = privateOnly,
                )
            }.fold(
                onSuccess = { meta ->
                    val envVar = "${BotSecretRepository.ENV_PREFIX}${meta.name}"
                    if (meta.hasValue && (meta.scopeBotId == null && !caller.isPrivate || meta.scopeBotId == caller.id)) {
                        PluginToolOutput(
                            true,
                            "✅ 密钥 `$envVar` 已就绪并自动注入你的命令环境；可直接在 Shell 中读取 `\$$envVar`，切勿尝试打印或编码输出明文。",
                        )
                    } else {
                        inbox?.admit(
                            botId = caller.id,
                            sourceKind = BotInboxSource.SECRET_REQUEST,
                            sourceId = meta.name,
                            reason = "请求填写密钥 ${meta.name}：${meta.purpose}",
                            sessionId = request.sessionId,
                            priority = 2,
                        )
                        PluginToolOutput(
                            true,
                            "🔐 已向「待处理」收件箱与 Bot 详情页发出密钥请求卡（环境变量：`$envVar`）。请提示用户在安全卡片中填写并保存后再继续执行相关命令。",
                        )
                    }
                },
                onFailure = { PluginToolOutput(false, "密钥请求失败：${it.message}") },
            )
        },
        PluginTool(
            id = "list-secrets",
            description = "列出当前 Bot 可用或已申请的密钥环境变量名及状态（不包含任何明文值）。",
            schema = pluginObjectSchema(emptyList(), emptyMap()),
        ) { request ->
            val secrets = secretRepository ?: return@PluginTool PluginToolOutput(false, "密钥服务未启用")
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可查看密钥列表")
            val items = secrets.listForBot(caller.id, caller.isPrivate)
            if (items.isEmpty()) {
                PluginToolOutput(true, "（当前暂无可用密钥；需要时请调用 request-secret）")
            } else {
                val lines = items.joinToString("\n") { meta ->
                    val status = if (meta.hasValue) "已就绪" else "待用户填写"
                    val scope = if (meta.scopeBotId != null) "仅此 Bot" else "公开团队共享"
                    "- ${BotSecretRepository.ENV_PREFIX}${meta.name} · $status · $scope · 用途：${meta.purpose}"
                }
                PluginToolOutput(true, lines)
            }
        },
    )
}
