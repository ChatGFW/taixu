package top.wkbin.taixu.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 存储周期自动维护偏好：默认关闭（opt-in），仅执行零副作用项
 * （死进程 PRoot 残留、超期归档日志、超期浏览器截图、到期工作区回收站批次）。
 */
class StorageMaintenancePreferences(private val store: DataStore<Preferences>) {
    val autoCleanupEnabled: Flow<Boolean> = store.data.map { it[autoCleanupEnabledKey] ?: false }

    suspend fun setAutoCleanupEnabled(enabled: Boolean) {
        store.edit { it[autoCleanupEnabledKey] = enabled }
    }

    val onlyCharging: Flow<Boolean> = store.data.map { it[onlyChargingKey] ?: true }

    suspend fun setOnlyCharging(value: Boolean) {
        store.edit { it[onlyChargingKey] = value }
    }

    val lastRunSummary: Flow<String> = store.data.map { it[lastRunSummaryKey].orEmpty() }

    suspend fun setLastRunSummary(summary: String) {
        store.edit {
            if (summary.isBlank()) it.remove(lastRunSummaryKey) else it[lastRunSummaryKey] = summary
        }
    }

    private companion object {
        val autoCleanupEnabledKey = booleanPreferencesKey("storage_auto_cleanup_enabled")
        val onlyChargingKey = booleanPreferencesKey("storage_auto_cleanup_only_charging")
        val lastRunSummaryKey = stringPreferencesKey("storage_auto_cleanup_last_summary")
    }
}

fun SettingsDataStore.storageMaintenancePreferences(): StorageMaintenancePreferences =
    StorageMaintenancePreferences(appearanceDataStore)
