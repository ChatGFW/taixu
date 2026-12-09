package top.wkbin.taixu.runtime.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AndroidReminderAlarmGateway.ACTION_REMINDER_FIRE) return
        val id = intent.getStringExtra(AndroidReminderAlarmGateway.EXTRA_REMINDER_ID)?.trim().orEmpty()
        if (id.isEmpty()) return
        ReminderCenter.onAlarmFired(context, id)
    }
}

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            ReminderCenter.recoverAfterBoot(context)
        }
    }
}
