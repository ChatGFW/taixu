package top.wkbin.taixu.harness.plugins

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.GroupTodoRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.harness.bot.BotOrchestrator
import top.wkbin.taixu.harness.bot.BotPeerLoopGuard
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.session.PromptSubmission

/**
 * 借鉴 DS-Bot 的轻量同伴协作与群共享待办：
 * - `message-bot`：向同伴私聊发送协作消息并唤醒对方（带隐私检查与循环速率限制）；
 * - `note-bot`：向同伴写入不唤醒对方的私下交接备注（追加到对方 `dialogue_notes.md`）；
 * - `group-todo`：读写本群共享待办清单（上限 100 条）。
 */
internal fun botPeerAndTodoTools(
    botRepository: PersonaBotRepository,
    groupRepository: GroupChatRepository,
    orchestrator: () -> BotOrchestrator,
    todoRepository: GroupTodoRepository?,
    memoryManager: BotMemoryManager?,
    loopGuard: BotPeerLoopGuard = BotPeerLoopGuard(),
): List<PluginTool> {
    val messageSchema = pluginObjectSchema(
        required = listOf("bot_name", "message"),
        properties = mapOf(
            "bot_name" to pluginStringProperty("接收消息的目标 Bot 名称"),
            "message" to pluginStringProperty("要发送的完整协作消息"),
        ),
    )
    val noteSchema = pluginObjectSchema(
        required = listOf("bot_name", "note"),
        properties = mapOf(
            "bot_name" to pluginStringProperty("接收备注的目标 Bot 名称"),
            "note" to pluginStringProperty("不唤醒对方的交接备注正文（不超过 600 字）"),
        ),
    )
    val todoSchema = pluginObjectSchema(
        required = listOf("action"),
        properties = mapOf(
            "action" to pluginStringProperty("操作：list / add / done / undone / remove / clear_done"),
            "group_id" to pluginStringProperty("群聊 ID；省略时自动解析当前群会话或所属的第一个群聊"),
            "title" to pluginStringProperty("新增待办标题（add 必填）"),
            "todo_id" to pluginStringProperty("待办 ID（done / undone / remove 必填）"),
            "assignee_bot_name" to pluginStringProperty("可选负责人 Bot 名称（add 可选）"),
        ),
    )
    return listOf(
        PluginTool(
            id = "message-bot",
            description = "向另一名非隐私 Bot 发送点对点协作消息（进入对方私聊并触发回应）。适用于简短询问或同步；独立重型任务请优先用 assign-task。",
            schema = messageSchema,
        ) { request ->
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "无法确认当前 Bot 身份")
            if (caller.isPrivate) {
                return@PluginTool PluginToolOutput(false, "隐私隔离：隐私 Bot 不能主动向其他 Bot 外发消息")
            }
            val targetName = request.arguments["bot_name"]?.jsonPrimitive?.content?.trim().orEmpty()
            val message = request.arguments["message"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (message.isEmpty()) return@PluginTool PluginToolOutput(false, "消息内容不能为空")
            val target = botRepository.findBotByName(targetName)
                ?: return@PluginTool PluginToolOutput(false, "找不到名为「$targetName」的 Bot")
            if (target.id == caller.id) return@PluginTool PluginToolOutput(false, "不能给自己发同伴消息")
            if (target.isPrivate) {
                return@PluginTool PluginToolOutput(false, "隐私隔离：禁止向隐私 Bot「${target.name}」发送消息")
            }
            loopGuard.tryAcquire(caller.id, target.id)?.let { blocked ->
                return@PluginTool PluginToolOutput(false, blocked)
            }
            val envelope = "【同伴协作消息 · 来自 ${caller.name}（${caller.role}）】\n${message.take(4_000)}"
            runCatching { orchestrator().sendMessageToBot(target.id, envelope) }.fold(
                onSuccess = { submission ->
                    when (submission) {
                        is PromptSubmission.Accepted -> PluginToolOutput(
                            true,
                            "✅ 已投递给 ${target.name}（任务=${submission.taskId ?: "已排队"}）",
                        )
                        is PromptSubmission.Rejected -> PluginToolOutput(
                            false,
                            "投递被拒绝：${submission.reason}",
                        )
                    }
                },
                onFailure = { PluginToolOutput(false, "发送失败：${it.message}") },
            )
        },
        PluginTool(
            id = "note-bot",
            description = "向另一名非隐私 Bot 留下私下交接备注（写入对方历史备忘笔记，不唤醒对方、不触发模型轮次）。",
            schema = noteSchema,
        ) { request ->
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "无法确认当前 Bot 身份")
            if (caller.isPrivate) {
                return@PluginTool PluginToolOutput(false, "隐私隔离：隐私 Bot 不能向其他 Bot 写入外部备注")
            }
            val mem = memoryManager ?: return@PluginTool PluginToolOutput(false, "记忆仓库未初始化")
            val targetName = request.arguments["bot_name"]?.jsonPrimitive?.content?.trim().orEmpty()
            val note = request.arguments["note"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (note.isEmpty()) return@PluginTool PluginToolOutput(false, "备注内容不能为空")
            val target = botRepository.findBotByName(targetName)
                ?: return@PluginTool PluginToolOutput(false, "找不到名为「$targetName」的 Bot")
            if (target.id == caller.id) return@PluginTool PluginToolOutput(false, "请直接用 memory-write 记录自己的笔记")
            if (target.isPrivate) {
                return@PluginTool PluginToolOutput(false, "隐私隔离：禁止向隐私 Bot「${target.name}」写入备注")
            }
            val stamp = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC).format(Instant.now())
            val cleanNote = note.replace('\n', ' ').take(600)
            val existing = runCatching { mem.readMemory(target.id, BotMemoryManager.DIALOGUE_NOTES) }.getOrDefault("")
            val appended = buildString {
                if (existing.isNotBlank()) {
                    append(existing.trimEnd())
                    appendLine()
                } else {
                    appendLine("# 历史工作备忘笔记")
                }
                appendLine("- $cleanNote [by: ${caller.name}; added: $stamp]")
            }
            runCatching {
                mem.writeMemory(target.id, BotMemoryManager.DIALOGUE_NOTES, appended, "note: 来自 ${caller.name} 的交接备注")
            }.fold(
                onSuccess = { PluginToolOutput(true, "✅ 已向 ${target.name} 留存私下备注（不唤醒对方）") },
                onFailure = { PluginToolOutput(false, "备注写入失败：${it.message}") },
            )
        },
        PluginTool(
            id = "group-todo",
            description = "管理群聊共享待办清单（list / add / done / undone / remove / clear_done），方便团队同步阶段任务与完成情况。",
            schema = todoSchema,
        ) { request ->
            val todos = todoRepository ?: return@PluginTool PluginToolOutput(false, "群待办服务未启用")
            val caller = botRepository.getBotBySessionId(request.sessionId)
                ?: return@PluginTool PluginToolOutput(false, "无法确认当前 Bot 身份")
            val requestedGroupId = request.arguments["group_id"]?.jsonPrimitive?.content
            val group = resolveTeamGroup(
                caller,
                request.sessionId,
                requestedGroupId,
                groupRepository,
                botRepository,
            ) ?: resolveGroup(caller, requestedGroupId, groupRepository)
                ?: return@PluginTool PluginToolOutput(false, "找不到所属群聊或你不是群成员")

            when (request.arguments["action"]?.jsonPrimitive?.content?.trim()?.lowercase()) {
                "list" -> {
                    val items = todos.listForGroup(group.id)
                    if (items.isEmpty()) {
                        PluginToolOutput(true, "群聊「${group.name}」暂无共享待办。")
                    } else {
                        val botsById = botRepository.listBots().associate { it.id to it.name }
                        val lines = items.joinToString("\n") { item ->
                            val box = if (item.done) "[x]" else "[ ]"
                            val owner = item.assigneeBotId?.let { " · 负责人=${botsById[it] ?: it}" }.orEmpty()
                            "- $box (${item.id}) ${item.title}$owner"
                        }
                        PluginToolOutput(true, "群聊「${group.name}」共享待办（共 ${items.size} 条）：\n$lines")
                    }
                }
                "add" -> {
                    val title = request.arguments["title"]?.jsonPrimitive?.content.orEmpty()
                    val assigneeName = request.arguments["assignee_bot_name"]?.jsonPrimitive?.content?.trim()
                    val assignee = if (!assigneeName.isNullOrEmpty()) {
                        groupRepository.getMembers(group.id).firstOrNull { it.name.equals(assigneeName, ignoreCase = true) }
                            ?: return@PluginTool PluginToolOutput(false, "本群中没有名为「$assigneeName」的成员")
                    } else null
                    runCatching {
                        todos.addTodo(group.id, title, assigneeBotId = assignee?.id, createdByBotId = caller.id)
                    }.fold(
                        onSuccess = { item ->
                            PluginToolOutput(true, "✅ 已添加群待办 (${item.id})：${item.title}")
                        },
                        onFailure = { PluginToolOutput(false, "添加待办失败：${it.message}") },
                    )
                }
                "done", "undone" -> {
                    val done = request.arguments["action"]?.jsonPrimitive?.content?.lowercase() == "done"
                    val id = request.arguments["todo_id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val updated = todos.setDone(group.id, id, done)
                        ?: return@PluginTool PluginToolOutput(false, "找不到待办 $id")
                    PluginToolOutput(true, "✅ 待办 (${updated.id}) 已标为${if (done) "已完成" else "未完成"}：${updated.title}")
                }
                "remove" -> {
                    val id = request.arguments["todo_id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val removed = todos.removeTodo(group.id, id)
                    PluginToolOutput(removed, if (removed) "✅ 已移除待办 ($id)" else "找不到待办 $id")
                }
                "clear_done" -> {
                    val count = todos.clearCompleted(group.id)
                    PluginToolOutput(true, "✅ 已清理 $count 条已完成待办")
                }
                else -> PluginToolOutput(false, "未知 action，请传 list / add / done / undone / remove / clear_done")
            }
        },
    )
}

internal suspend fun buildBotCollaborationContext(
    sessionId: String,
    botRepository: PersonaBotRepository,
    todoRepository: GroupTodoRepository?,
    orchestrator: () -> BotOrchestrator,
): String {
    val caller = botRepository.getBotBySessionId(sessionId) ?: return ""
    val isPrivateDm = caller.sessionId == sessionId
    val groupId = if (!isPrivateDm) runCatching { orchestrator().groupIdForSession(sessionId) }.getOrNull() else null
    val openTodos = if (groupId != null && todoRepository != null) {
        runCatching { todoRepository.listForGroup(groupId).filter { !it.done } }.getOrDefault(emptyList())
    } else {
        emptyList()
    }
    return buildString {
        if (isPrivateDm && caller.isMainBot) {
            appendLine("【统帅（主控 Bot）组队与调度守则】")
            appendLine("- 用户要求组建团队或启动多角色项目时：先 list-bots 查看现有成员 → 缺角色用 create-bot 孵化 → manage-group(action=\"create\") 建群并拉入成员 → group-todo(action=\"add\") 写入首期阶段清单。")
            appendLine("- 建群完成后告知群名称，界面会自动向用户展示一键进群卡片；跨团队通用规范可经 bot-memory 的 memory-write(scope=\"team\", path=\"MEMORY.md\") 沉淀。")
        }
        appendLine("【凭据与交接规范】缺外部 API Key/密码时严禁索要明文，必须调用 plugin.taixu.bot-management 的 request-secret 并在命令中读取 \$TAIXU_SECRET_<NAME>；调整自身职责/目录可用 update-bot。")
        if (!caller.isPrivate) {
            appendLine("向同伴留不打扰的交接便签用 note-bot；需唤醒对方简短答复用 message-bot。")
        }
        if (openTodos.isNotEmpty()) {
            val names = runCatching { botRepository.listBots().associate { it.id to it.name } }.getOrDefault(emptyMap())
            appendLine()
            appendLine("【本群未完成共享待办（共 ${openTodos.size} 条，完成后请用 group-todo 勾选 done）】")
            openTodos.take(12).forEach { item ->
                val owner = item.assigneeBotId?.let { " · 负责人=${names[it] ?: it}" }.orEmpty()
                appendLine("- [ ] (${item.id}) ${item.title}$owner")
            }
        }
    }.trimEnd()
}
