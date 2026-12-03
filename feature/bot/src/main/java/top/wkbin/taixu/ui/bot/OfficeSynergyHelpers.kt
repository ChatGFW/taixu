package top.wkbin.taixu.ui.bot

import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAssignmentStatus
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.core.model.bot.GroupTodoItem

/**
 * 合并后台独立任务 [BotAssignment] 与群共享待办 [GroupTodoItem] 到像素办公室白板与看板浮层。
 */
internal fun buildOfficeBoardTasks(
    assignments: List<BotAssignment>,
    todos: List<GroupTodoItem>,
    members: List<Bot>,
    now: Long,
): List<OfficeBoardTask> {
    val memberById = members.associateBy { it.id }
    val fallbackBot = members.firstOrNull { it.isMainBot } ?: members.firstOrNull()
    val fromAssignments = assignments.map { task ->
        val end = task.finishedAt ?: if (task.status.isActive) now else task.startedAt
        OfficeBoardTask(
            id = task.id,
            botId = task.botId,
            title = task.title,
            owner = task.botName,
            column = officeBoardColumn(task.status),
            elapsedSeconds = ((end - task.startedAt).coerceAtLeast(0L)) / 1000L,
            failed = task.status == BotAssignmentStatus.FAILED,
            dependsOn = task.dependsOn.mapNotNull { id ->
                assignments.firstOrNull { it.id == id }?.title
            }.take(2),
        )
    }
    val fromTodos = todos.map { item ->
        val ownerBot = item.assigneeBotId?.let { memberById[it] } ?: fallbackBot
        val end = if (item.done) item.updatedAt else now
        OfficeBoardTask(
            id = "todo:${item.id}",
            botId = ownerBot?.id.orEmpty(),
            title = item.title,
            owner = ownerBot?.name ?: "群共享",
            column = if (item.done) OfficeBoardColumn.DONE else OfficeBoardColumn.TODO,
            elapsedSeconds = ((end - item.createdAt).coerceAtLeast(0L)) / 1000L,
            failed = false,
            dependsOn = emptyList(),
        )
    }
    return fromAssignments + fromTodos
}

/**
 * 扫描最近群聊消息中的 `note-bot` / `message-bot` 工具调用，生成像素小人走去对方工位递黄色便利贴的微交互。
 */
internal fun extractNoteHandoffs(
    messages: List<GroupMessage>,
    members: List<Bot>,
    now: Long,
): List<OfficeWalkHandoff> {
    if (members.size < 2 || messages.isEmpty()) return emptyList()
    val memberById = members.associateBy { it.id }
    val out = ArrayList<OfficeWalkHandoff>(2)
    for (msg in messages.asReversed()) {
        if (msg.senderType != GroupSenderType.BOT || msg.senderId !in memberById) continue
        val recent = msg.isStreaming || (now - msg.timestamp in 0..NOTE_HANDOFF_WINDOW_MS)
        if (!recent) continue
        for (step in msg.steps.asReversed()) {
            val lower = step.name.lowercase()
            if (!lower.endsWith("note-bot") && !lower.endsWith("message-bot")) continue
            val targetName = step.detail?.let { detail ->
                BOT_NAME_ARG_REGEX.find(detail)?.groupValues?.getOrNull(1)?.trim()
            } ?: continue
            val target = members.firstOrNull { it.name.equals(targetName, ignoreCase = true) } ?: continue
            if (target.id == msg.senderId) continue
            val startedAt = if (msg.isStreaming) (now - 400L) else msg.timestamp
            out += OfficeWalkHandoff(
                taskId = "note:${step.id}",
                fromBotId = msg.senderId,
                toBotId = target.id,
                completedAt = startedAt,
                stickyNote = true,
            )
            if (out.size >= 2) return out
        }
    }
    return out
}

private const val NOTE_HANDOFF_WINDOW_MS = 6_000L
private val BOT_NAME_ARG_REGEX = Regex("""bot_name=([^,\n]+)""")
