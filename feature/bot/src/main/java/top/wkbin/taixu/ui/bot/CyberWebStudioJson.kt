package top.wkbin.taixu.ui.bot

import org.json.JSONArray
import org.json.JSONObject
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAssignmentStatus
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.core.model.bot.GroupTodoItem

internal fun buildStudioStateJson(
    members: List<Bot>,
    states: Map<String, BotAvatarState>,
    stateLabels: Map<String, String>,
    assignmentByBot: Map<String, BotAssignment?>,
    assignments: List<BotAssignment>,
    todos: List<GroupTodoItem>,
    waitingSessionIds: Set<String>,
    secretWaitingBotIds: Set<String>,
    liveTextByBot: Map<String, String?>,
    links: List<OfficeReportLink>,
    selectedId: String?,
    darkCanvas: Boolean,
    browserTakeover: Boolean = false,
    nowMs: Long,
): String {
    val botsArray = JSONArray()
    members.forEach { bot ->
        val st = states[bot.id] ?: BotAvatarState.IDLE
        val waiting = bot.sessionId in waitingSessionIds || bot.id in secretWaitingBotIds
        val task = assignmentByBot[bot.id]
        val activeTask = task?.takeIf { it.status.isActive }
        val elapsedSec = activeTask?.let { ((nowMs - it.startedAt).coerceAtLeast(0L)) / 1000L } ?: 0L
        val bubble = when {
            bot.id in secretWaitingBotIds -> "⚠️ 待密钥授权"
            bot.sessionId in waitingSessionIds -> "⚠️ 待审批确认"
            st != BotAvatarState.IDLE -> liveTextByBot[bot.id] ?: stateLabels[bot.id].orEmpty()
            else -> ""
        }
        botsArray.put(
            JSONObject().apply {
                put("id", bot.id)
                put("name", bot.name)
                put("role", bot.role)
                put("color", bot.colorHex)
                put("isMain", bot.isMainBot)
                put("state", st.name)
                put("waiting", waiting)
                put("bubble", bubble)
                put("taskTitle", activeTask?.title.orEmpty())
                put("taskElapsed", elapsedSec)
            },
        )
    }

    val linksArray = JSONArray()
    links.forEach { link ->
        linksArray.put(
            JSONObject().apply {
                put("from", link.fromBotId)
                put("to", link.toBotId)
                put("active", link.active)
                put("failed", link.failed)
            },
        )
    }

    val tasksArray = JSONArray()
    assignments.take(24).forEach { a ->
        tasksArray.put(
            JSONObject().apply {
                put("id", a.id)
                put("botId", a.botId)
                put("botName", a.botName)
                put("title", a.title)
                put("status", a.status.name)
                put("independent", a.independent)
                put("summary", a.summary?.take(280).orEmpty())
                put("error", a.error?.take(200).orEmpty())
                put("reportTo", a.reportToBotId.orEmpty())
                put("completedRecent", a.status == BotAssignmentStatus.COMPLETED && (nowMs - (a.finishedAt ?: a.startedAt)) in 0..8_000L)
            },
        )
    }

    val todosArray = JSONArray()
    todos.forEach { item ->
        todosArray.put(
            JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("done", item.done)
            },
        )
    }

    return JSONObject().apply {
        put("dark", darkCanvas)
        put("takeover", browserTakeover)
        put("selectedId", selectedId ?: JSONObject.NULL)
        put("bots", botsArray)
        put("links", linksArray)
        put("assignments", tasksArray)
        put("todos", todosArray)
    }.toString()
}
