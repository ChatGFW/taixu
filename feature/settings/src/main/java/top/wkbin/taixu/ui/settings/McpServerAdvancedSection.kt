package top.wkbin.taixu.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.McpClientPreferences
import top.wkbin.taixu.core.model.McpServerAdvancedConfig
import top.wkbin.taixu.core.model.McpToolLoadingMode
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.TaiXuHaptics
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

/**
 * 单个 MCP 服务器的高级连接项编辑（工具加载方式、超时与断线重连次数/间隔；留空逐项 unset 回退默认提示值）。
 */
@Composable
internal fun McpServerAdvancedSection(serverId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clientPrefs = previewOrNull { koinInject<McpClientPreferences>() }
    val savedFlow = remember(clientPrefs, serverId) {
        clientPrefs?.advancedConfig(serverId) ?: flowOf(McpServerAdvancedConfig())
    }
    val saved by savedFlow.collectAsStateWithLifecycle(initialValue = McpServerAdvancedConfig())

    var loadingMode by remember(serverId) { mutableStateOf(saved.toolLoadingMode) }
    var connectTimeoutText by remember(serverId) { mutableStateOf(saved.connectTimeoutSec?.toString().orEmpty()) }
    var callTimeoutText by remember(serverId) { mutableStateOf(saved.callTimeoutSec?.toString().orEmpty()) }
    var maxReconnectText by remember(serverId) { mutableStateOf(saved.maxReconnectAttempts?.toString().orEmpty()) }
    var reconnectDelayText by remember(serverId) { mutableStateOf(saved.reconnectDelaySec?.toString().orEmpty()) }

    LaunchedEffect(saved) {
        loadingMode = saved.toolLoadingMode
        connectTimeoutText = saved.connectTimeoutSec?.toString().orEmpty()
        callTimeoutText = saved.callTimeoutSec?.toString().orEmpty()
        maxReconnectText = saved.maxReconnectAttempts?.toString().orEmpty()
        reconnectDelayText = saved.reconnectDelaySec?.toString().orEmpty()
    }

    val draft = McpServerAdvancedConfig(
        toolLoadingMode = loadingMode,
        connectTimeoutSec = connectTimeoutText.trim().toIntOrNull(),
        callTimeoutSec = callTimeoutText.trim().toIntOrNull(),
        maxReconnectAttempts = maxReconnectText.trim().toIntOrNull(),
        reconnectDelaySec = reconnectDelayText.trim().toIntOrNull(),
    ).normalized()
    val dirty = draft != saved

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "高级连接与工具加载",
            style = RuntimeTheme.typography.titleSmall,
            color = RuntimeTheme.colorScheme.primary,
        )
        Text(
            text = "留空数值字段将恢复为默认提示值（逐项 unset，不覆盖其余子项）",
            style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McpToolLoadingMode.entries.forEach { mode ->
                RuntimeFilterChip(
                    selected = loadingMode == mode,
                    onClick = {
                        TaiXuHaptics.toggle(context)
                        loadingMode = mode
                    },
                    label = { Text(mode.label) },
                    shape = RuntimeTheme.shapes.small,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeFilledTextField(
                value = connectTimeoutText,
                onValueChange = { raw -> connectTimeoutText = raw.filter(Char::isDigit).take(4) },
                labelText = "连接超时 (秒)",
                placeholder = { Text("默认 ${McpServerAdvancedConfig.DEFAULT_CONNECT_TIMEOUT_SEC}s") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            RuntimeFilledTextField(
                value = callTimeoutText,
                onValueChange = { raw -> callTimeoutText = raw.filter(Char::isDigit).take(4) },
                labelText = "调用超时 (秒)",
                placeholder = { Text("默认 ${McpServerAdvancedConfig.DEFAULT_CALL_TIMEOUT_SEC}s") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeFilledTextField(
                value = maxReconnectText,
                onValueChange = { raw -> maxReconnectText = raw.filter(Char::isDigit).take(3) },
                labelText = "重连次数",
                placeholder = { Text("默认 ${McpServerAdvancedConfig.DEFAULT_MAX_RECONNECT_ATTEMPTS} 次") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            RuntimeFilledTextField(
                value = reconnectDelayText,
                onValueChange = { raw -> reconnectDelayText = raw.filter(Char::isDigit).take(4) },
                labelText = "重连间隔 (秒)",
                placeholder = { Text("默认 ${McpServerAdvancedConfig.DEFAULT_RECONNECT_DELAY_SEC}s") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (clientPrefs != null && (dirty || !saved.isDefault)) {
            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                if (!saved.isDefault) {
                    RuntimeTextButton(
                        onClick = {
                            scope.launch {
                                clientPrefs.setAdvancedConfig(serverId, McpServerAdvancedConfig())
                                TaiXuHaptics.tap(context)
                                Toast.makeText(context, "已恢复高级项默认值", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text("恢复默认") }
                }
                if (dirty) {
                    RuntimeOutlinedButton(
                        onClick = {
                            scope.launch {
                                clientPrefs.setAdvancedConfig(serverId, draft)
                                TaiXuHaptics.finished(context, onceKey = "mcp-advanced:$serverId")
                                Toast.makeText(context, "高级配置已保存", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text("保存高级项") }
                }
            }
        }
    }
}
