package top.wkbin.taixu.harness.plugins

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.MemoryScopeKind
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator

/**
 * Bot 的 Git 记忆能力：上下文注入 + 个人/群聊/团队三层读写工具。
 *
 * 上下文以插件背景资料形式进入提示（会话内冻结）；写入只允许 Markdown，
 * 每次落盘自动形成一条 Git 提交，可在 Bot 详情页回滚。
 */
fun botMemoryPlugin(
    botRepository: PersonaBotRepository,
    memoryManager: BotMemoryManager,
    residentMemory: BotResidentMemory,
    scopedCoordinator: ScopedBotMemoryCoordinator? = null,
): HarnessPlugin {
    val descriptor = botMemoryDescriptor()
    val readSchema = pluginObjectSchema(
        required = listOf("path"),
        properties = mapOf(
            "path" to pluginStringProperty("相对记忆路径，如 persona.md、preferences.md、MEMORY.md 或 knowledge/api.md"),
            "scope" to pluginStringProperty("记忆作用域：own（个人，默认）/ group（本群共享）/ team（团队全局）"),
            "group_id" to pluginStringProperty("当 scope=group 时的群聊 ID；省略时使用当前群会话所属群"),
            "target_bot_name" to pluginStringProperty("当 scope=own 时可选读取其他公开同伴的名称（隐私 Bot 不可读）"),
        ),
    )
    val writeSchema = pluginObjectSchema(
        required = listOf("path", "content"),
        properties = mapOf(
            "path" to pluginStringProperty("相对记忆路径，仅允许 .md；group/team 主文件通常为 MEMORY.md"),
            "content" to pluginStringProperty("要写入的完整 Markdown 内容（禁止写入明文 API Key/密码）"),
            "commit_message" to pluginStringProperty("Git 提交说明；省略时自动生成"),
            "scope" to pluginStringProperty("记忆作用域：own（默认）/ group（群共享）/ team（团队共享）"),
            "group_id" to pluginStringProperty("当 scope=group 时的群聊 ID；省略时自动解析"),
            "target_bot_name" to pluginStringProperty("仅主控 Bot 可代为修改其他公开同伴的记忆"),
        ),
    )
    val listSchema = pluginObjectSchema(
        required = emptyList(),
        properties = mapOf(
            "scope" to pluginStringProperty("记忆作用域：own（默认）/ group / team"),
            "group_id" to pluginStringProperty("当 scope=group 时的群聊 ID（可选）"),
        ),
    )
    val historySchema = pluginObjectSchema(
        required = emptyList(),
        properties = mapOf("limit" to pluginIntegerProperty("返回的提交数量，1-30", minimum = 1, maximum = 30)),
    )
    return HarnessPlugin(
        descriptor = descriptor,
        contexts = listOf(
            PluginContext("memory-context") { request ->
                val bot = botRepository.getBotBySessionId(request.sessionId) ?: return@PluginContext ""
                residentMemory.render(bot.id, request.sessionId)
            },
        ),
        tools = listOf(
            PluginTool(
                id = "memory-read",
                description = "读取个人（own）、本群共享（group）或团队全局（team）的 Git 记忆文件；也可传入 target_bot_name 只读查看公开同伴记忆。",
                schema = readSchema,
            ) { request ->
                val bot = requireBot(request.sessionId, botRepository)
                    ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可使用记忆工具")
                val path = request.arguments["path"]?.jsonPrimitive?.content.orEmpty()
                val scope = request.arguments["scope"]?.jsonPrimitive?.content
                val groupId = request.arguments["group_id"]?.jsonPrimitive?.content
                val targetBot = request.arguments["target_bot_name"]?.jsonPrimitive?.content
                runCatching {
                    if (scopedCoordinator != null && (!scope.isNullOrBlank() || !targetBot.isNullOrBlank())) {
                        scopedCoordinator.readScoped(bot, request.sessionId, scope, path, groupId, targetBot)
                    } else {
                        memoryManager.readMemory(bot.id, path)
                    }
                }.fold(
                    onSuccess = { content ->
                        PluginToolOutput(true, content.ifBlank { "（文件为空或不存在）" }.take(MAX_TOOL_CHARS))
                    },
                    onFailure = {
                        if (it is CancellationException) throw it
                        PluginToolOutput(false, "记忆读取失败：${it.message}")
                    },
                )
            },
            PluginTool(
                id = "memory-write",
                description = "写入并提交一条长效记忆（支持 own 个人记忆、group 本群共享记忆、team 团队记忆）；只允许 Markdown，严禁保存密钥。",
                schema = writeSchema,
            ) { request ->
                val bot = requireBot(request.sessionId, botRepository)
                    ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可使用记忆工具")
                val path = request.arguments["path"]?.jsonPrimitive?.content.orEmpty()
                val content = request.arguments["content"]?.jsonPrimitive?.content.orEmpty()
                val scope = request.arguments["scope"]?.jsonPrimitive?.content
                val groupId = request.arguments["group_id"]?.jsonPrimitive?.content
                val targetBot = request.arguments["target_bot_name"]?.jsonPrimitive?.content
                val message = request.arguments["commit_message"]?.jsonPrimitive?.content
                    ?.takeIf { it.isNotBlank() } ?: "memory: 更新 $path"
                runCatching {
                    if (scopedCoordinator != null) {
                        val outcome = scopedCoordinator.writeScopedDetailed(
                            bot, request.sessionId, scope, path, content, message.take(120), groupId, targetBot,
                        )
                        if (outcome.commit != null) {
                            val cleanPath = outcome.path.trim().trimStart('/')
                            when {
                                outcome.scopeKind == MemoryScopeKind.GROUP &&
                                    cleanPath.equals(ScopedBotMemoryCoordinator.GROUP_MAIN_FILE, ignoreCase = true) ->
                                    residentMemory.invalidateGroup(outcome.targetId)
                                outcome.scopeKind == MemoryScopeKind.TEAM &&
                                    cleanPath.equals(ScopedBotMemoryCoordinator.TEAM_MAIN_FILE, ignoreCase = true) ->
                                    residentMemory.invalidateTeam()
                                outcome.scopeKind == MemoryScopeKind.BOT &&
                                    cleanPath.equals(BotMemoryManager.PERSONA, ignoreCase = true) ->
                                    residentMemory.invalidateBot(outcome.targetId)
                            }
                        }
                        outcome.commit
                    } else {
                        ScopedBotMemoryCoordinator.rejectLikelySecrets(content)
                        val commit = memoryManager.writeMemory(bot.id, path, content, message.take(120))
                        if (commit != null && path.trim().trimStart('/').equals(BotMemoryManager.PERSONA, ignoreCase = true)) {
                            residentMemory.invalidateBot(bot.id)
                        }
                        commit
                    }
                }.fold(
                    onSuccess = { commit ->
                        PluginToolOutput(true, "✅ 已提交 $path${commit?.let { " (${it.shortHash})" } ?: "（内容未变化）"}")
                    },
                    onFailure = {
                        if (it is CancellationException) throw it
                        PluginToolOutput(false, "记忆写入失败：${it.message}")
                    },
                )
            },
            PluginTool(
                id = "memory-list",
                description = "列出个人（own）、群聊（group）或团队（team）记忆仓库中的文件与大小。",
                schema = listSchema,
            ) { request ->
                val bot = requireBot(request.sessionId, botRepository)
                    ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可使用记忆工具")
                val scope = request.arguments["scope"]?.jsonPrimitive?.content
                val groupId = request.arguments["group_id"]?.jsonPrimitive?.content
                runCatching {
                    if (scopedCoordinator != null && !scope.isNullOrBlank()) {
                        scopedCoordinator.listScoped(bot, request.sessionId, scope, groupId)
                    } else {
                        memoryManager.listFiles(bot.id)
                    }
                }.fold(
                    onSuccess = { files ->
                        val text = if (files.isEmpty()) "（记忆仓库为空）" else files.joinToString("\n") { "${it.path} · ${it.sizeBytes}B" }
                        PluginToolOutput(true, text.take(MAX_TOOL_CHARS))
                    },
                    onFailure = {
                        if (it is CancellationException) throw it
                        PluginToolOutput(false, "列表获取失败：${it.message}")
                    },
                )
            },
            PluginTool(
                id = "memory-history",
                description = "查看当前 Bot 记忆仓库的提交时间线。",
                schema = historySchema,
            ) { request ->
                val bot = requireBot(request.sessionId, botRepository)
                    ?: return@PluginTool PluginToolOutput(false, "仅 Bot 会话可使用记忆工具")
                val limit = request.arguments["limit"]?.jsonPrimitive?.content?.toIntOrNull()?.coerceIn(1, 30) ?: 10
                val commits = memoryManager.getCommitHistory(bot.id, limit)
                val text = if (commits.isEmpty()) "（暂无提交）" else commits.joinToString("\n") {
                    "${it.shortHash} · ${it.message} · ${it.author}"
                }
                PluginToolOutput(true, text.take(MAX_TOOL_CHARS))
            },
        ),
    )
}

private suspend fun requireBot(
    sessionId: String,
    botRepository: PersonaBotRepository,
) = botRepository.getBotBySessionId(sessionId)

private const val MAX_TOOL_CHARS = 24_000
