package top.wkbin.taixu.runtime.gui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

enum class GuiConfirmDecision {
    ALLOW_ONCE,
    ALLOW_ROUND,
    DENY,
    UNAVAILABLE,
}

interface GuiConfirmPrompter {
    suspend fun requestConfirmation(
        verdict: GuiSafetyVerdict,
        packageName: String?,
        allowRound: Boolean,
    ): GuiConfirmDecision
}

/**
 * 悬浮横幅通知交互确认门禁：
 * 当 GUI Agent 在后台或其它应用界面触及敏感确认词（支付、转账、删除、卸载等）时，
 * 弹出高优先级头部横幅通知，提供「允许一次 / 本轮允许 / 拒绝」按钮并在 30 秒超时后默认拒绝。
 *
 * 每个请求绑定一次性随机 Action 与非导出广播接收器，避免伪造外部广播绕过确认。
 */
class GuiNotificationConfirmGate(
    private val context: Context,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : GuiConfirmPrompter {
    private val appContext = context.applicationContext
    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val nextId = AtomicInteger(4400)

    fun isAvailable(): Boolean = runCatching {
        val nm = notificationManager ?: return false
        ensureChannel(nm)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val channel = nm.getNotificationChannel(CHANNEL_CONFIRM) ?: return false
        if (channel.importance < NotificationManager.IMPORTANCE_HIGH) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && channel.group != null) {
            if (nm.getNotificationChannelGroup(channel.group)?.isBlocked == true) return false
        }
        true
    }.getOrDefault(false)

    override suspend fun requestConfirmation(
        verdict: GuiSafetyVerdict,
        packageName: String?,
        allowRound: Boolean,
    ): GuiConfirmDecision {
        val nm = notificationManager ?: return GuiConfirmDecision.UNAVAILABLE
        if (!isAvailable()) return GuiConfirmDecision.UNAVAILABLE

        val notificationId = nextId.incrementAndGet()
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val action = "${appContext.packageName}.GUI_CONFIRM.$nonce"
        val pendingIntents = mutableListOf<PendingIntent>()

        fun broadcastIntent(choice: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                appContext,
                notificationId * 8 + code,
                Intent(action).setPackage(appContext.packageName).putExtra(EXTRA_CHOICE, choice),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            ).also { pendingIntents += it }

        val effectiveTimeout = timeoutMs.coerceIn(5_000L, 120_000L)
        val answer = withTimeoutOrNull(effectiveTimeout) {
            suspendCancellableCoroutine<GuiConfirmDecision> { cont ->
                var registered = false
                lateinit var receiver: BroadcastReceiver
                fun cleanup() {
                    pendingIntents.forEach { runCatching { it.cancel() } }
                    if (registered) {
                        registered = false
                        runCatching { appContext.unregisterReceiver(receiver) }
                    }
                    runCatching { nm.cancel(TAG, notificationId) }
                }
                receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        if (intent.action != action) return
                        val decision = when (intent.getStringExtra(EXTRA_CHOICE)) {
                            CHOICE_ALLOW -> GuiConfirmDecision.ALLOW_ONCE
                            CHOICE_ROUND -> if (allowRound) GuiConfirmDecision.ALLOW_ROUND else GuiConfirmDecision.ALLOW_ONCE
                            else -> GuiConfirmDecision.DENY
                        }
                        cleanup()
                        if (cont.isActive) cont.resume(decision)
                    }
                }
                cont.invokeOnCancellation { cleanup() }
                try {
                    ContextCompat.registerReceiver(
                        appContext,
                        receiver,
                        IntentFilter(action),
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    registered = true

                    val iconRes = appContext.applicationInfo.icon.takeIf { it != 0 }
                        ?: android.R.drawable.ic_dialog_alert
                    val term = verdict.matchedTerm?.take(24).orEmpty()
                    val title = if (term.isNotEmpty()) "太墟 GUI 安全确认 · $term" else "太墟 GUI 安全确认"
                    val targetPkg = packageName?.takeIf { it.isNotBlank() } ?: "当前应用"
                    val body = "${verdict.reason}（目标：$targetPkg，30 秒未确认自动拒绝）"

                    val builder = buildNotificationBuilder(nm)
                        .setSmallIcon(iconRes)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setStyle(Notification.BigTextStyle().bigText(body))
                        .setCategory(Notification.CATEGORY_REMINDER)
                        .setOngoing(false)
                        .setAutoCancel(false)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setPublicVersion(
                            buildNotificationBuilder(nm)
                                .setSmallIcon(iconRes)
                                .setContentTitle("太墟请求执行敏感界面操作")
                                .build(),
                        )
                        .setDeleteIntent(broadcastIntent(CHOICE_DENY, 7))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        builder.setTimeoutAfter(effectiveTimeout)
                    }
                    builder.addAction(
                        Notification.Action.Builder(null, "允许一次", broadcastIntent(CHOICE_ALLOW, 0)).build(),
                    )
                    if (allowRound) {
                        builder.addAction(
                            Notification.Action.Builder(null, "本轮允许", broadcastIntent(CHOICE_ROUND, 1)).build(),
                        )
                    }
                    builder.addAction(
                        Notification.Action.Builder(null, "拒绝", broadcastIntent(CHOICE_DENY, 2)).build(),
                    )
                    nm.notify(TAG, notificationId, builder.build())
                } catch (_: Throwable) {
                    cleanup()
                    if (cont.isActive) cont.resume(GuiConfirmDecision.UNAVAILABLE)
                }
            }
        } ?: GuiConfirmDecision.DENY

        pendingIntents.forEach { runCatching { it.cancel() } }
        runCatching { nm.cancel(TAG, notificationId) }
        return answer
    }

    private fun buildNotificationBuilder(nm: NotificationManager): Notification.Builder {
        ensureChannel(nm)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(appContext, CHANNEL_CONFIRM)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(appContext).setPriority(Notification.PRIORITY_HIGH)
        }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONFIRM, "GUI 安全确认", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "太墟执行敏感手机界面点击前弹出确认横幅"
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val CHANNEL_CONFIRM = "taixu-gui-confirm"
        private const val TAG = "taixu-gui-gate"
        private const val EXTRA_CHOICE = "choice"
        private const val CHOICE_ALLOW = "allow"
        private const val CHOICE_ROUND = "round"
        private const val CHOICE_DENY = "deny"
        private const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
