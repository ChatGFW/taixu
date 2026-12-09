package top.wkbin.taixu.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import top.wkbin.taixu.core.model.XuanCatDisplayMode

data class XuanCatConfig(
    val overlayEnabled: Boolean = false,
    val displayMode: XuanCatDisplayMode = XuanCatDisplayMode.ISLAND,
    val showInChatWelcome: Boolean = true,
    val hideDuringCapture: Boolean = true,
    val perchOnComposer: Boolean = true,
    val floatingChatAvatar: Boolean = true,
)

/**
 * 太墟·小玄猫吉祥物偏好配置：
 * - 聊天欢迎页互动形象（默认开，纯矢量零包体）；
 * - 桌面全局悬浮窗 / 灵动岛开关（默认关，需悬浮窗权限）；
 * - 手机操控截屏自动遁形（默认开，防止截屏识别遮挡）。
 */
class XuanCatPreferences(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore)

    val config: Flow<XuanCatConfig> = dataStore.data.map { prefs ->
        XuanCatConfig(
            overlayEnabled = prefs[OVERLAY_ENABLED] ?: false,
            displayMode = XuanCatDisplayMode.fromId(prefs[DISPLAY_MODE]),
            showInChatWelcome = prefs[SHOW_IN_CHAT_WELCOME] ?: true,
            hideDuringCapture = prefs[HIDE_DURING_CAPTURE] ?: true,
            perchOnComposer = prefs[PERCH_ON_COMPOSER] ?: true,
            floatingChatAvatar = prefs[FLOATING_CHAT_AVATAR] ?: true,
        )
    }

    suspend fun setOverlayEnabled(enabled: Boolean) {
        dataStore.edit { it[OVERLAY_ENABLED] = enabled }
    }

    suspend fun setDisplayMode(mode: XuanCatDisplayMode) {
        dataStore.edit { it[DISPLAY_MODE] = mode.id }
    }

    suspend fun setShowInChatWelcome(enabled: Boolean) {
        dataStore.edit { it[SHOW_IN_CHAT_WELCOME] = enabled }
    }

    suspend fun setHideDuringCapture(enabled: Boolean) {
        dataStore.edit { it[HIDE_DURING_CAPTURE] = enabled }
    }

    suspend fun setPerchOnComposer(enabled: Boolean) {
        dataStore.edit { it[PERCH_ON_COMPOSER] = enabled }
    }

    suspend fun setFloatingChatAvatar(enabled: Boolean) {
        dataStore.edit { it[FLOATING_CHAT_AVATAR] = enabled }
    }

    private companion object {
        val PERCH_ON_COMPOSER = booleanPreferencesKey("xuancat_perch_on_composer")
        val FLOATING_CHAT_AVATAR = booleanPreferencesKey("xuancat_floating_chat_avatar")
        val OVERLAY_ENABLED = booleanPreferencesKey("xuancat_overlay_enabled")
        val DISPLAY_MODE = stringPreferencesKey("xuancat_display_mode")
        val SHOW_IN_CHAT_WELCOME = booleanPreferencesKey("xuancat_show_in_chat_welcome")
        val HIDE_DURING_CAPTURE = booleanPreferencesKey("xuancat_hide_during_capture")
    }
}
