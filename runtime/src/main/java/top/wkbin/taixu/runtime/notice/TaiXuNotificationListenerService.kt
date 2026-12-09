package top.wkbin.taixu.runtime.notice

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 系统通知收件箱监听服务（仅在用户显式启用 + 已授权 + 设备解锁时采集非敏感通知原文摘要）。
 */
class TaiXuNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        NoticeInboxCenter.initialize(applicationContext)
        NoticeInboxCenter.listenerConnected = true
    }

    override fun onListenerDisconnected() {
        NoticeInboxCenter.listenerConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return
        NoticeInboxCenter.initialize(applicationContext)
        if (!NoticeInboxCenter.access(applicationContext).open) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        val ongoing = (flags and Notification.FLAG_ONGOING_EVENT) != 0
        val foreground = (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        if (!NoticeFilter.acceptsCategory(notification.category, ongoing = ongoing, foreground = foreground)) {
            return
        }

        val extras = notification.extras
        val fields = listOfNotNull(
            extras?.getCharSequence(Notification.EXTRA_TITLE),
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras?.getCharSequence(Notification.EXTRA_TEXT),
            extras?.getCharSequence(Notification.EXTRA_SUB_TEXT),
        )
        val filtered = NoticeFilter.segment(fields) ?: return
        val appLabel = resolveAppLabel(pkg)
        NoticeInboxCenter.recordNotification(
            packageName = pkg,
            appLabel = appLabel,
            rawKey = sbn.key ?: "${sbn.id}:${sbn.tag.orEmpty()}",
            postedAtMs = sbn.postTime,
            text = filtered,
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return
        NoticeInboxCenter.removeNotification(
            packageName = pkg,
            rawKey = sbn.key ?: "${sbn.id}:${sbn.tag.orEmpty()}",
        )
    }

    private fun resolveAppLabel(packageName: String): String = runCatching {
        val pm = packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        pm.getApplicationLabel(info)?.toString()?.trim().orEmpty()
    }.getOrDefault(packageName).ifBlank { packageName }
}
