package top.wkbin.taixu.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import top.wkbin.taixu.MainActivity
import top.wkbin.taixu.R
import top.wkbin.taixu.core.common.text.safeTake
import top.wkbin.taixu.core.model.SessionRunState

internal class AgentNotifications(private val context: Context) {
    private val keyguardManager by lazy {
        runCatching { context.getSystemService(KeyguardManager::class.java) }.getOrNull()
    }

    fun isDeviceLocked(): Boolean =
        runCatching { keyguardManager?.isKeyguardLocked == true }.getOrDefault(false)

    private fun openApp(sessionId: String?) = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).setData(identity(sessionId, "open"))
            .putExtra(AgentForegroundService.EXTRA_SESSION_ID, sessionId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun identity(sessionId: String?, action: String): Uri = Uri.Builder()
        .scheme("taixu").authority("agent-notification").appendPath(sessionId ?: "all").appendPath(action).build()

    private fun publicFallback(
        publicTitle: String,
        publicText: String,
        summary: Boolean = false,
    ): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.taixu_notification)
        .setContentTitle(publicTitle)
        .setContentText(publicText)
        .setGroup(GROUP_KEY)
        .setGroupSummary(summary)
        .build()

    private fun base(
        title: String,
        text: String,
        sessionId: String?,
        publicTitle: String,
        publicText: String,
    ) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.taixu_notification)
        .setContentTitle(title)
        .setContentText(text.lineSequence().first())
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(openApp(sessionId))
        .setOnlyAlertOnce(true)
        .setGroup(GROUP_KEY)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicFallback(publicTitle, publicText, summary = sessionId == null))

    fun running(sessionId: String?, title: String, text: String, startedAt: Long, waiting: Boolean = false): Notification {
        val publicTitle = if (waiting) "太墟 · 等待你的审批" else "太墟 · 任务运行中"
        val publicText = "解锁屏幕后查看任务执行详情"
        val locked = isDeviceLocked()
        val shownTitle = if (locked) publicTitle else title
        val shownText = if (locked) publicText else text
        val stop = PendingIntent.getService(
            context,
            0,
            Intent(context, AgentForegroundService::class.java).setAction(AgentForegroundService.ACTION_STOP)
                .setData(identity(sessionId, "stop")).putExtra(AgentForegroundService.EXTRA_SESSION_ID, sessionId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = base(shownTitle, shownText, sessionId, publicTitle, publicText)
            .setOngoing(true)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setProgress(0, 0, !waiting)
            .setGroupSummary(sessionId == null)
            .addAction(R.drawable.taixu_notification, context.getString(R.string.taixu_notification_stop), stop)
        LiveUpdateNotificationAdapter.applyRunningExtras(context, builder, sessionId, shownTitle, shownText, waiting)
        return builder.build()
    }

    fun settled(sessionId: String, title: String, state: SessionRunState, status: String?, allowReply: Boolean = true): Notification {
        val outcome = when (state) {
            SessionRunState.COMPLETED -> "任务已完成"
            SessionRunState.FAILED -> "执行失败"
            else -> "已停止，结果待核对"
        }
        val publicTitle = "太墟 · $outcome"
        val publicText = "解锁屏幕后查看完整结果"
        val locked = isDeviceLocked()
        val shownTitle = if (locked) publicTitle else "$title · $outcome"
        val shownText = if (locked) publicText else (status?.safeTake(240)?.takeIf { it.isNotBlank() } ?: outcome)
        val builder = base(shownTitle, shownText, sessionId, publicTitle, publicText)
            .setOngoing(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (allowReply && !locked) {
            val reply = PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, AgentReplyReceiver::class.java).setData(identity(sessionId, "reply"))
                    .putExtra(AgentForegroundService.EXTRA_SESSION_ID, sessionId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            builder.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.taixu_notification,
                    context.getString(R.string.taixu_notification_reply),
                    reply,
                ).addRemoteInput(
                    RemoteInput.Builder(AgentForegroundService.KEY_REPLY)
                        .setLabel(context.getString(R.string.taixu_notification_reply_to, title)).build(),
                ).build(),
            )
        }
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "taixu-agent-v5"
        const val GROUP_KEY = "taixu-agent-progress"
        const val SUMMARY_ID = 2001
        const val SESSION_ID = 2002
    }
}
