package top.wkbin.taixu.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import top.wkbin.taixu.core.model.SlimModeConfig

/** 精简模式显隐偏好，暴露在 [AppearancePreferences] 上；默认全开启完整体验。 */
internal class SlimModePreferences(private val store: DataStore<Preferences>) {
    val config: Flow<SlimModeConfig> = store.data.map { prefs ->
        SlimModeConfig(
            hideBots = prefs[HIDE_BOTS] ?: false,
            hideWorkspace = prefs[HIDE_WORKSPACE] ?: false,
            hideBrowser = prefs[HIDE_BROWSER] ?: false,
            hideXuanCat = prefs[HIDE_XUANCAT] ?: false,
        )
    }

    suspend fun setConfig(next: SlimModeConfig) {
        store.edit { prefs ->
            prefs[HIDE_BOTS] = next.hideBots
            prefs[HIDE_WORKSPACE] = next.hideWorkspace
            prefs[HIDE_BROWSER] = next.hideBrowser
            prefs[HIDE_XUANCAT] = next.hideXuanCat
        }
    }

    private companion object {
        val HIDE_BOTS = booleanPreferencesKey("slim_mode_hide_bots")
        val HIDE_WORKSPACE = booleanPreferencesKey("slim_mode_hide_workspace")
        val HIDE_BROWSER = booleanPreferencesKey("slim_mode_hide_browser")
        val HIDE_XUANCAT = booleanPreferencesKey("slim_mode_hide_xuancat")
    }
}
