package top.wkbin.taixu.runtime.notice

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import java.security.SecureRandom
import java.util.Locale

/**
 * 系统通知收件箱运行时中心：
 * 管理开关状态、系统通知使用权检测、匿名键摘要以及只读摘要格式化。
 */
object NoticeInboxCenter {
    private const val PREFS_NAME = "taixu_notice_inbox_prefs"
    private const val KEY_ENABLED = "enabled"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    var listenerConnected: Boolean = false
        internal set

    private val inbox = NoticeInbox()
    private val ids: NoticeIds by lazy {
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
        NoticeIds(secret)
    }

    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, false)
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(context: Context, value: Boolean) {
        val app = context.applicationContext
        appContext = app
        enabled = value
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .apply()
        if (!value) {
            inbox.clear()
        }
    }

    fun isListenerGranted(context: Context): Boolean = runCatching {
        val component = ComponentName(context.packageName, TaiXuNotificationListenerService::class.java.name)
        val raw = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        if (raw.isBlank()) return@runCatching false
        raw.split(':').any { token ->
            val parsed = ComponentName.unflattenFromString(token.trim())
            parsed != null && parsed.packageName == component.packageName && parsed.className == component.className
        }
    }.getOrDefault(false)

    fun isDeviceUnlocked(context: Context): Boolean = runCatching {
        val kg = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        kg == null || !kg.isDeviceLocked
    }.getOrDefault(true)

    fun access(context: Context): NoticeAccess = NoticeAccess(
        enabled = enabled,
        granted = isListenerGranted(context),
        unlocked = isDeviceUnlocked(context),
    )

    fun cachedCount(): Int = inbox.size()

    fun clear() {
        inbox.clear()
    }

    fun statusSummary(context: Context): String {
        val acc = access(context)
        return when {
            !acc.enabled -> "未启用（开启后配合系统通知使用权，可让智能体读取近期非敏感系统通知）"
            !acc.granted -> "已开启开关，但尚未授予系统「通知使用权」"
            !listenerConnected -> "已授权通知使用权，等待系统绑定监听服务"
            else -> "运行中 · 当前内存缓存 ${inbox.size()} 条通知（验证码与密码类通知自动拦截）"
        }
    }

    fun openListenerSettings(context: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    internal fun recordNotification(
        packageName: String,
        appLabel: String,
        rawKey: String,
        postedAtMs: Long,
        text: String,
    ) {
        inbox.add(
            packageName = packageName,
            appLabel = appLabel,
            anonKey = ids.digest("notice", "$packageName\u0000$rawKey"),
            postedAtMs = postedAtMs,
            text = text,
        )
    }

    internal fun removeNotification(packageName: String, rawKey: String) {
        inbox.remove(ids.digest("notice", "$packageName\u0000$rawKey"))
    }

    fun readRecentSummary(
        context: Context? = null,
        packageFilter: String? = null,
        limit: Int = 15,
    ): String {
        val ctx = context?.applicationContext ?: appContext
            ?: return "系统通知收件箱尚未完成应用初始化。"
        val acc = access(ctx)
        if (!acc.enabled) {
            return "系统通知收件箱未启用。请引导用户前往「设置 → 手机操作模型 → 系统通知收件箱」开启。"
        }
        if (!acc.granted) {
            return "尚未获得系统「通知使用权」。请引导用户在设置中授权太墟读取通知后重试。"
        }
        if (!acc.unlocked) {
            return "设备处于锁屏状态，出于隐私保护拒绝读取系统通知；请解锁设备后重试。"
        }
        val items = inbox.snapshot(packageFilter = packageFilter, limit = limit)
        if (items.isEmpty()) {
            val hint = if (packageFilter.isNullOrBlank()) "近期暂无可读取的系统通知" else "应用 $packageFilter 近期暂无可读取通知"
            return "$hint（注意：验证码、动态码、密码及常驻前台通知已被自动过滤）。"
        }
        val now = System.currentTimeMillis()
        return buildString {
            appendLine("近期系统通知（共 ${items.size} 条，验证码/密码类已自动屏蔽）：")
            items.forEachIndexed { idx, item ->
                val agoSec = ((now - item.latestAtMs).coerceAtLeast(0L)) / 1000L
                val timeTag = when {
                    agoSec < 60L -> "${agoSec}秒前"
                    agoSec < 3600L -> "${agoSec / 60L}分钟前"
                    else -> String.format(Locale.ROOT, "%.1f小时前", agoSec / 3600.0)
                }
                val body = item.segments.joinToString(" | ") { it.text }
                appendLine("${idx + 1}. [${item.appLabel}] (${item.packageName}) · $timeTag")
                appendLine("   $body")
            }
        }.trimEnd()
    }
}
