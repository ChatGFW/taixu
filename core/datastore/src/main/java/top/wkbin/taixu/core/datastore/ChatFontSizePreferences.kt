package top.wkbin.taixu.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.map

/** 对话阅读区正文字号偏好（独立于全局界面缩放），暴露在 [AppearancePreferences] 上。 */
internal class ChatFontSizePreferences(private val store: DataStore<Preferences>) {
    val fontSizeSp = store.data.map { prefs ->
        (prefs[CHAT_FONT_SIZE_SP] ?: DEFAULT_CHAT_FONT_SIZE_SP).coerceIn(MIN_CHAT_FONT_SIZE_SP, MAX_CHAT_FONT_SIZE_SP)
    }

    suspend fun setFontSizeSp(sp: Int) {
        val clamped = sp.coerceIn(MIN_CHAT_FONT_SIZE_SP, MAX_CHAT_FONT_SIZE_SP)
        store.edit { it[CHAT_FONT_SIZE_SP] = clamped }
    }

    companion object {
        const val MIN_CHAT_FONT_SIZE_SP = 10
        const val MAX_CHAT_FONT_SIZE_SP = 28
        const val DEFAULT_CHAT_FONT_SIZE_SP = 15
        private val CHAT_FONT_SIZE_SP = intPreferencesKey("chat_reading_font_size_sp")
    }
}
