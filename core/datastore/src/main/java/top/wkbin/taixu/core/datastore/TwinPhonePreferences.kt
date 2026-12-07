package top.wkbin.taixu.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 离开太墟时分身画中画（PiP）的触发策略（对齐 Twoyi 0.7.5「离开时画中画」开关）。
 */
enum class TwinPhonePipMode(val storedValue: String) {
    ALWAYS("always"),
    TASK_ONLY("task_only"),
    OFF("off");

    companion object {
        fun fromStored(raw: String?): TwinPhonePipMode =
            entries.firstOrNull { it.storedValue == raw } ?: TASK_ONLY
    }
}

class TwinPhonePreferences(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore)

    val pipMode: Flow<TwinPhonePipMode> = dataStore.data.map {
        TwinPhonePipMode.fromStored(it[PIP_MODE])
    }

    suspend fun setPipMode(mode: TwinPhonePipMode) {
        dataStore.edit { it[PIP_MODE] = mode.storedValue }
    }

    private companion object {
        val PIP_MODE = stringPreferencesKey("twin_phone_pip_mode")
    }
}
