package top.wkbin.taixu.harness.plugins

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.core.model.bot.GroupReplyMode
import top.wkbin.taixu.harness.bot.BotOrchestrator

/**
 * 借鉴 DS-Bot 一句话组队与自配置：
 * - `update-bot`：普通 Bot 可调整自身（名称/职责/人格/专属目录）；主控 Bot 可调整其他非隐私 Bot；
 * - `manage-group`：主控 Bot 可创建群聊，主控与群管理员可更新群资料、回复模式及增减非隐私成员。
 */
internal fun botProfileAndGroupTools(
    botRepository: PersonaBotRepository,
    groupRepository: GroupChatRepository,
    orchestrator: () -> BotOrchestrator,
): List<PluginTool> {
    val updateSchema = pluginObjectSchema(
        required = emptyList(),
        properties = mapOf(
            "target_bot_name" to pluginStringProperty("目标 Bot 名称；省略时更新当前 Bot 自身（修改他人仅主控可用）"),
            "name" to pluginStringProperty("新名称（可选）"),
            "role" to pluginStringProperty("新职责（可选）"),
            "system_prompt" to pluginStringProperty("新的人格与工作约束（可选，同步更新 persona.md）"),
            "model_id" to pluginStringProperty("供应商档案 ID（仅主控修改他人或已开启自助切模时可用）"),
            "model" to pluginStringProperty("具体模型名（可选）"),
            "workspace_path" to pluginStringProperty("专属工作文件夹，如 /workspace/frontend，传空串恢复共享工作区"),
        ),
    )
    val groupSchema = pluginObjectSchema(
        required = listOf("action"),
        properties = mapOf(
            "action" to pluginStringProperty("操作类型：list / create / update / add_member / remove_member"),
            "group_id" to pluginStringProperty("目标群聊 ID（update / add_member / remove_member 必填）"),
            "name" to pluginStringProperty("群聊名称（create 必填，update 可选）"),
            "description" to pluginStringProperty("群聊说明或公告（可选）"),
            "reply_mode" to pluginStringProperty("回复模式：admin_first（管理员先答）或 all_members（全员轮流）"),
            "member_names" to pluginStringArrayProperty("创建群聊时的初始成员名称列表（主控会自动作为管理员加入）", "Bot 名称"),
            "bot_name" to pluginStringProperty("add_member / remove_member 的目标成员名称"),
        ),
    )
    return listOf(
        PluginTool(
            id = "update-bot",
            description = "修改当前 Bot 自身配置（名称、职责、人格设定、工作目录）；主控 Bot 也可指定 target_bot_name 修改其他非隐私成员。权限与隐私开关仅限用户在界面操作。",
            schema = updateSchema,
        ) { request ->
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "无法确认当前 Bot 身份")
            val targetName = request.arguments["target_bot_name"]?.jsonPrimitive?.content?.trim().orEmpty()
            val target = if (targetName.isEmpty() || targetName.equals(caller.name, ignoreCase = true)) {
                caller
            } else {
                if (!caller.isMainBot) return@PluginTool PluginToolOutput(false, MAIN_BOT_ONLY)
                val found = botRepository.findBotByName(targetName)
                    ?: return@PluginTool PluginToolOutput(false, "找不到名为「$targetName」的 Bot")
                if (found.isPrivate) {
                    return@PluginTool PluginToolOutput(false, "隐私隔离：禁止其他 Bot 修改隐私 Bot「${found.name}」")
                }
                found
            }
            val nextModelId = request.arguments["model_id"]?.jsonPrimitive?.content?.trim()
            val nextVariant = request.arguments["model"]?.jsonPrimitive?.content?.trim()
            if ((nextModelId != null || nextVariant != null) && !caller.isMainBot && !target.allowModelSelection) {
                return@PluginTool PluginToolOutput(false, "当前成员未开启自助切换模型权限")
            }
            val workspaceRaw = request.arguments["workspace_path"]?.jsonPrimitive?.content
            runCatching {
                if (workspaceRaw != null) {
                    orchestrator().updateBot(
                        botId = target.id,
                        name = request.arguments["name"]?.jsonPrimitive?.content ?: target.name,
                        role = request.arguments["role"]?.jsonPrimitive?.content ?: target.role,
                        systemPrompt = request.arguments["system_prompt"]?.jsonPrimitive?.content ?: target.systemPrompt,
                        modelId = nextModelId ?: target.modelId,
                        modelVariant = nextVariant ?: target.modelVariant,
                        isMainBot = target.isMainBot,
                        workspacePath = workspaceRaw,
                    )
                } else {
                    orchestrator().updateBot(
                        botId = target.id,
                        name = request.arguments["name"]?.jsonPrimitive?.content ?: target.name,
                        role = request.arguments["role"]?.jsonPrimitive?.content ?: target.role,
                        systemPrompt = request.arguments["system_prompt"]?.jsonPrimitive?.content ?: target.systemPrompt,
                        modelId = nextModelId ?: target.modelId,
                        modelVariant = nextVariant ?: target.modelVariant,
                        isMainBot = target.isMainBot,
                    )
                }
            }.fold(
                onSuccess = { updated ->
                    PluginToolOutput(
                        true,
                        "✅ 已更新 ${updated.name}（${updated.role}）" +
                            (updated.workspacePath?.let { " · 工作目录=$it" } ?: ""),
                    )
                },
                onFailure = {
                    if (it is CancellationException) throw it
                    PluginToolOutput(false, "更新失败：${it.message}")
                },
            )
        },
        PluginTool(
            id = "manage-group",
            description = "查询、创建或管理群聊（list / create / update / add_member / remove_member）。创建群聊限主控 Bot；管理本群限主控或本群管理员。删除群聊仅限用户操作。",
            schema = groupSchema,
        ) { request ->
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "无法确认当前 Bot 身份")
            when (request.arguments["action"]?.jsonPrimitive?.content?.trim()?.lowercase()) {
                "list" -> {
                    val all = botRepository.listBots()
                    val nameById = all.associate { it.id to it.name }
                    val groups = groupRepository.listGroupsVisibleTo(caller)
                    if (groups.isEmpty()) PluginToolOutput(true, "（暂无群聊）")
                    else PluginToolOutput(
                        true,
                        groups.joinToString("\n") { g ->
                            "- group_id=\"${g.id}\" · 「${g.name}」 · 管理员=${nameById[g.adminBotId] ?: g.adminBotId} · 模式=${g.replyMode}"
                        }.take(BOT_TOOL_MAX_CHARS),
                    )
                }
                "create" -> {
                    if (!caller.isMainBot) return@PluginTool PluginToolOutput(false, MAIN_BOT_ONLY)
                    val groupName = request.arguments["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                    if (groupName.isBlank()) return@PluginTool PluginToolOutput(false, "创建群聊需要提供 name")
                    val mode = parseReplyMode(request.arguments["reply_mode"]?.jsonPrimitive?.content)
                    val desc = request.arguments["description"]?.jsonPrimitive?.content?.trim().orEmpty().take(200)
                    val memberNames = request.stringArray("member_names")
                    val resolvedMembers = mutableListOf(caller)
                    for (mName in memberNames) {
                        val bot = botRepository.findBotByName(mName.trim())
                            ?: return@PluginTool PluginToolOutput(false, "找不到成员「$mName」")
                        if (bot.isPrivate) return@PluginTool PluginToolOutput(false, "隐私 Bot「${bot.name}」不能加入群聊")
                        if (resolvedMembers.none { it.id == bot.id }) resolvedMembers += bot
                    }
                    val group = GroupChat(
                        id = UUID.randomUUID().toString(),
                        name = groupName.take(40),
                        adminBotId = caller.id,
                        description = desc,
                        createdAt = System.currentTimeMillis(),
                        replyMode = mode ?: GroupReplyMode.ADMIN_FIRST,
                    )
                    runCatching {
                        groupRepository.saveGroup(group)
                        resolvedMembers.forEachIndexed { idx, bot ->
                            groupRepository.addMember(group.id, bot.id, idx)
                        }
                    }.fold(
                        onSuccess = {
                            PluginToolOutput(
                                true,
                                "✅ 已创建群聊「${group.name}」（group_id=${group.id}），成员：${resolvedMembers.joinToString("、") { it.name }}",
                            )
                        },
                        onFailure = {
                            if (it is CancellationException) throw it
                            PluginToolOutput(false, "创建群聊失败：${it.message}")
                        },
                    )
                }
                "update" -> {
                    val groupId = request.arguments["group_id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val group = groupRepository.getGroup(groupId)
                        ?: return@PluginTool PluginToolOutput(false, "找不到群聊 $groupId")
                    if (!caller.isMainBot && group.adminBotId != caller.id) {
                        return@PluginTool PluginToolOutput(false, "仅主控 Bot 或本群管理员可修改群资料")
                    }
                    val next = group.copy(
                        name = request.arguments["name"]?.jsonPrimitive?.content?.trim()?.take(40)?.ifBlank { group.name } ?: group.name,
                        description = request.arguments["description"]?.jsonPrimitive?.content?.trim()?.take(200) ?: group.description,
                        replyMode = parseReplyMode(request.arguments["reply_mode"]?.jsonPrimitive?.content) ?: group.replyMode,
                    )
                    groupRepository.saveGroup(next)
                    PluginToolOutput(true, "✅ 已更新群聊「${next.name}」（模式=${next.replyMode}）")
                }
                "add_member", "remove_member" -> {
                    val action = request.arguments["action"]?.jsonPrimitive?.content?.trim()?.lowercase()
                    val groupId = request.arguments["group_id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val group = groupRepository.getGroup(groupId)
                        ?: return@PluginTool PluginToolOutput(false, "找不到群聊 $groupId")
                    if (!caller.isMainBot && group.adminBotId != caller.id) {
                        return@PluginTool PluginToolOutput(false, "仅主控 Bot 或本群管理员可增减群成员")
                    }
                    val botName = request.arguments["bot_name"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val target = botRepository.findBotByName(botName)
                        ?: return@PluginTool PluginToolOutput(false, "找不到名为「$botName」的 Bot")
                    runCatching {
                        if (action == "add_member") {
                            require(!target.isPrivate) { "隐私 Bot「${target.name}」不能加入群聊" }
                            val current = groupRepository.getMembers(group.id)
                            if (current.none { it.id == target.id }) {
                                groupRepository.addMember(group.id, target.id, current.size)
                            }
                            "✅ 已将 ${target.name} 加入群聊「${group.name}」"
                        } else {
                            require(target.id != group.adminBotId) {
                                "不能直接移除本群现任管理员「${target.name}」；请先在群设置中转让管理员或解散群聊"
                            }
                            groupRepository.removeMember(group.id, target.id)
                            "✅ 已将 ${target.name} 移出群聊「${group.name}」"
                        }
                    }.fold(
                        onSuccess = { PluginToolOutput(true, it) },
                        onFailure = {
                            if (it is CancellationException) throw it
                            PluginToolOutput(false, "成员变更失败：${it.message}")
                        },
                    )
                }
                else -> PluginToolOutput(false, "未知 action，请传 list / create / update / add_member / remove_member")
            }
        },
    )
}

private suspend fun GroupChatRepository.listGroupsVisibleTo(caller: top.wkbin.taixu.core.model.bot.Bot): List<GroupChat> =
    (if (caller.isMainBot) observeGroups() else observeGroupsForBot(caller.id)).first()

private fun parseReplyMode(raw: String?): GroupReplyMode? = when (raw?.trim()?.lowercase()) {
    "admin_first", "admin" -> GroupReplyMode.ADMIN_FIRST
    "all_members", "all" -> GroupReplyMode.ALL_MEMBERS
    else -> null
}
