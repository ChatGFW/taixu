package top.wkbin.taixu.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.model.McpIdlePolicy
import top.wkbin.taixu.core.model.McpServerAdvancedConfig

/** Client-side process policy, separate from the externally accessible MCP server preferences. */
class McpClientPreferences(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val mapSerializer = MapSerializer(String.serializer(), McpServerAdvancedConfig.serializer())

    val idleTimeoutMinutes = dataStore.data.map {
        McpIdlePolicy.normalize(it[IDLE_MINUTES] ?: McpIdlePolicy.DEFAULT_MINUTES)
    }

    val allAdvancedConfigs: Flow<Map<String, McpServerAdvancedConfig>> = dataStore.data.map { prefs ->
        decodeMap(prefs[SERVER_ADVANCED_JSON])
    }

    fun advancedConfig(serverId: String): Flow<McpServerAdvancedConfig> =
        allAdvancedConfigs.map { it[serverId] ?: McpServerAdvancedConfig() }

    suspend fun setIdleTimeoutMinutes(minutes: Int) {
        dataStore.edit { it[IDLE_MINUTES] = McpIdlePolicy.normalize(minutes) }
    }

    suspend fun setAdvancedConfig(serverId: String, config: McpServerAdvancedConfig) {
        val cleanId = serverId.trim()
        if (cleanId.isEmpty()) return
        val normalized = config.normalized()
        dataStore.edit { prefs ->
            val current = decodeMap(prefs[SERVER_ADVANCED_JSON]).toMutableMap()
            if (normalized.isDefault) {
                current.remove(cleanId)
            } else {
                current[cleanId] = normalized
            }
            if (current.isEmpty()) {
                prefs.remove(SERVER_ADVANCED_JSON)
            } else {
                prefs[SERVER_ADVANCED_JSON] = json.encodeToString(mapSerializer, current)
            }
        }
    }

    private fun decodeMap(raw: String?): Map<String, McpServerAdvancedConfig> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString(mapSerializer, raw) }.getOrDefault(emptyMap())
    }

    private companion object {
        val IDLE_MINUTES = intPreferencesKey("mcp_client_stdio_idle_minutes")
        val SERVER_ADVANCED_JSON = stringPreferencesKey("mcp_server_advanced_configs_json")
    }
}
