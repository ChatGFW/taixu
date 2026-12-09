package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.runtime.reminder.ReminderCenter

/**
 * 宿主离线提醒工具执行器（`reminder_list` / `reminder_manage`）：
 * 基于持久化账本与 Android `AlarmManager` 设定、查询与取消离线定时提醒。
 */
internal object HostReminderActionExecutor {

    fun list(args: JsonObject): Pair<Boolean, String> {
        val includeHistory = args["include_history"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false
        return true to ReminderCenter.formatListSummary(includeHistory)
    }

    fun manage(args: JsonObject): Pair<Boolean, String> {
        val scheduler = ReminderCenter.currentScheduler()
            ?: return false to "离线提醒中心尚未初始化。"
        val op = JsonArgs.requireString(args, "op").trim().lowercase()
        return when (op) {
            "create", "add", "schedule" -> {
                val text = JsonArgs.requireString(args, "text")
                val delayRaw = args["delay_minutes"]?.jsonPrimitive?.content?.trim()
                val res = if (!delayRaw.isNullOrEmpty()) {
                    val mins = delayRaw.toLongOrNull() ?: return false to "delay_minutes 必须是整数分钟数"
                    scheduler.scheduleAfterMinutes(text, mins)
                } else {
                    val date = JsonArgs.requireString(args, "local_date")
                    val time = JsonArgs.requireString(args, "local_time")
                    val zone = JsonArgs.optionalString(args, "zone_id") ?: java.time.ZoneId.systemDefault().id
                    scheduler.scheduleLocal(text, date, time, zone)
                }
                res.fold(
                    onSuccess = { entry ->
                        true to "已设定离线提醒 [${entry.id}]：${entry.localDate} ${entry.localTime} (${entry.zoneId}) · ${entry.text}"
                    },
                    onFailure = { err ->
                        false to "创建提醒失败：${err.message ?: err::class.java.simpleName}"
                    },
                )
            }
            "cancel", "delete", "remove" -> {
                val id = JsonArgs.requireString(args, "id")
                val cancelled = scheduler.cancel(id)
                    ?: return false to "未找到 ID 为「$id」的提醒。"
                true to "已取消提醒 [${cancelled.id}]：${cancelled.text}"
            }
            else -> false to "不支持的 reminder_manage 操作：$op（仅支持 create / cancel）"
        }
    }
}
