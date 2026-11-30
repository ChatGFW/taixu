package top.wkbin.taixu.service

import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import top.wkbin.taixu.R

/**
 * Android 16+ Live Updates 与 Xiaomi HyperOS 焦点通知 / 超级岛适配。
 *
 * 仅在当前系统支持时注入平台 extras：
 * - Android 16 (API 36+)：请求系统将该持续通知提升为 Live Update（实况芯片/状态栏进度）。
 * - 小米 HyperOS：先检测 `notification_focus_protocol` 与 SystemUI `canShowFocus` 准入，
 *   再生成受 3072 UTF-8 字节上限约束的 `miui.focus.param` 模板。
 */
internal object LiveUpdateNotificationAdapter {

    const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    const val EXTRA_MIUI_FOCUS_PARAM = "miui.focus.param"
    const val EXTRA_MIUI_FOCUS_PICS = "miui.focus.pics"
    const val MIUI_PIC_ICON = "miui.focus.pic_icon"
    const val PARAM_MAX_BYTES = 3072

    private const val PROTOCOL_SETTING = "notification_focus_protocol"
    private const val FOCUS_PROVIDER_URI = "content://miui.statusbar.notification.public"
    private const val CHECK_TTL_MS = 60_000L
    private const val ISLAND_CHARS = 6

    @Volatile
    private var cachedFocusAccess: Pair<Long, Boolean>? = null

    fun isXiaomiBrand(
        manufacturer: String? = Build.MANUFACTURER,
        brand: String? = Build.BRAND,
    ): Boolean {
        val m = manufacturer?.trim()?.lowercase().orEmpty()
        val b = brand?.trim()?.lowercase().orEmpty()
        return listOf("xiaomi", "redmi", "poco").any { key -> m.startsWith(key) || b.startsWith(key) }
    }

    fun applyRunningExtras(
        context: Context,
        builder: NotificationCompat.Builder,
        sessionId: String?,
        title: String,
        body: String,
        waiting: Boolean,
    ) {
        val chipWord = if (waiting) "待批准" else "执行中"
        if (canRequestPromotedOngoing(context)) {
            builder.addExtras(Bundle().apply {
                putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            })
        }
        if (canShowHyperOsFocus(context)) {
            val paramJson = buildHyperOsFocusParam(
                business = if (sessionId == null) "taixu_agent_summary" else "taixu_agent_session",
                chipWord = chipWord,
                title = title,
                content = body.lineSequence().firstOrNull().orEmpty(),
            )
            val icon = Icon.createWithResource(context, R.drawable.taixu_notification)
            builder.addExtras(Bundle().apply {
                putString(EXTRA_MIUI_FOCUS_PARAM, paramJson)
                putBundle(EXTRA_MIUI_FOCUS_PICS, Bundle().apply { putParcelable(MIUI_PIC_ICON, icon) })
            })
        }
    }

    /**
     * 构建符合 HyperOS 字节上限的 `miui.focus.param` JSON；超限时依次收缩正文与标题。
     */
    internal fun buildHyperOsFocusParam(
        business: String,
        chipWord: String,
        title: String,
        content: String,
        maxBytes: Int = PARAM_MAX_BYTES,
    ): String {
        val word = chipWord.trim().ifEmpty { "太墟" }.take(ISLAND_CHARS)
        var currentTitle = title.trim().ifEmpty { "太墟任务" }
        var currentContent = content.trim()
        while (true) {
            val payload = focusTemplateJson(business, word, currentTitle, currentContent).toString()
            if (payload.toByteArray(Charsets.UTF_8).size <= maxBytes) return payload
            if (currentContent.isNotEmpty()) {
                currentContent = currentContent.take(currentContent.length / 2)
            } else if (currentTitle.length > 8) {
                currentTitle = currentTitle.take(currentTitle.length / 2)
            } else {
                return payload
            }
        }
    }

    private fun focusTemplateJson(
        business: String,
        word: String,
        title: String,
        content: String,
    ): JsonObject {
        val picInfo = mapToJson(mapOf("type" to 1, "pic" to MIUI_PIC_ICON))
        return mapToJson(
            mapOf(
                "param_v2" to mapOf(
                    "protocol" to 1,
                    "business" to business,
                    "updatable" to true,
                    "enableFloat" to false,
                    "ticker" to "$word · $title",
                    "aodTitle" to word,
                    "param_island" to mapOf(
                        "islandProperty" to 1,
                        "bigIslandArea" to mapOf(
                            "imageTextInfoLeft" to mapOf(
                                "type" to 1,
                                "picInfo" to picInfo,
                                "textInfo" to mapOf("title" to word),
                            ),
                        ),
                        "smallIslandArea" to mapOf("picInfo" to picInfo),
                    ),
                    "baseInfo" to mapOf(
                        "type" to 2,
                        "title" to title,
                        "content" to content,
                    ),
                ),
            ),
        )
    }

    private fun mapToJson(map: Map<String, Any?>): JsonObject =
        JsonObject(map.mapValues { (_, v) -> valueToJson(v) })

    private fun valueToJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to valueToJson(v) })
        is Iterable<*> -> JsonArray(value.map { valueToJson(it) })
        else -> JsonPrimitive(value.toString())
    }

    private fun canRequestPromotedOngoing(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
            method.invoke(nm) as? Boolean ?: true
        }.getOrDefault(true)
    }

    private fun canShowHyperOsFocus(context: Context): Boolean {
        if (!isXiaomiBrand()) return false
        val now = SystemClock.elapsedRealtime()
        cachedFocusAccess?.let { (at, ok) -> if (now - at < CHECK_TTL_MS) return ok }
        val protocol = runCatching {
            Settings.System.getInt(context.contentResolver, PROTOCOL_SETTING, 0)
        }.getOrDefault(0)
        val ok = protocol >= 1 && runCatching {
            val extras = Bundle().apply { putString("package", context.packageName) }
            context.contentResolver.call(
                Uri.parse(FOCUS_PROVIDER_URI),
                "canShowFocus",
                null,
                extras,
            )?.getBoolean("canShowFocus", false) == true
        }.getOrDefault(false)
        cachedFocusAccess = now to ok
        return ok
    }
}