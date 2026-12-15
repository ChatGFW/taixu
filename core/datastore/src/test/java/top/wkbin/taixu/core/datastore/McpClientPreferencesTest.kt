package top.wkbin.taixu.core.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.datastore.RequiresAtomicRenameOverwrite
import top.wkbin.taixu.core.model.McpServerAdvancedConfig
import top.wkbin.taixu.core.model.McpToolLoadingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder


class McpClientPreferencesTest {
    @get:Rule val temporary = TemporaryFolder()
    @get:Rule val renameGuard = RequiresAtomicRenameOverwrite()
    @Test fun idlePolicyPersistsAndBoundsImportedValues() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(temporary.root, "mcp.preferences_pb") })
            val prefs = McpClientPreferences(store)
            assertEquals(10, prefs.idleTimeoutMinutes.first())
            prefs.setIdleTimeoutMinutes(3)
            assertEquals(3, McpClientPreferences(store).idleTimeoutMinutes.first())
            prefs.setIdleTimeoutMinutes(-1)
            assertEquals(1, prefs.idleTimeoutMinutes.first())
            prefs.setIdleTimeoutMinutes(Int.MAX_VALUE)
            assertEquals(60, prefs.idleTimeoutMinutes.first())

            // Per-server advanced config bounds, per-field unset, and default cleanup
            prefs.setAdvancedConfig(
                "srv_1",
                McpServerAdvancedConfig(
                    toolLoadingMode = McpToolLoadingMode.LAZY,
                    connectTimeoutSec = 1,
                    callTimeoutSec = 9999,
                    maxReconnectAttempts = 5,
                    reconnectDelaySec = 10,
                ),
            )
            val saved = prefs.advancedConfig("srv_1").first()
            assertEquals(McpToolLoadingMode.LAZY, saved.toolLoadingMode)
            assertEquals(McpServerAdvancedConfig.MIN_CONNECT_TIMEOUT_SEC, saved.connectTimeoutSec)
            assertEquals(McpServerAdvancedConfig.MAX_CALL_TIMEOUT_SEC, saved.callTimeoutSec)
            assertEquals(5, saved.maxReconnectAttempts)
            assertEquals(10, saved.reconnectDelaySec)

            // 逐项 unset：将 connectTimeoutSec 清空为 null，保留其它字段
            prefs.setAdvancedConfig("srv_1", saved.copy(connectTimeoutSec = null))
            val partial = prefs.advancedConfig("srv_1").first()
            assertNull(partial.connectTimeoutSec)
            assertEquals(McpServerAdvancedConfig.DEFAULT_CONNECT_TIMEOUT_SEC, partial.effectiveConnectTimeoutSec)
            assertEquals(5, partial.maxReconnectAttempts)

            // 全部恢复默认后自动清除条目
            prefs.setAdvancedConfig("srv_1", McpServerAdvancedConfig())
            assertTrue(prefs.allAdvancedConfigs.first().isEmpty())
        } finally { scope.cancel() }
    }
}
