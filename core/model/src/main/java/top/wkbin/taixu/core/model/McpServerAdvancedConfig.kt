package top.wkbin.taixu.core.model

import kotlinx.serialization.Serializable

/** 单个 MCP 服务的工具加载方式（对齐 dsh-Go 0.3 工具加载配置）。 */
@Serializable
enum class McpToolLoadingMode(val id: String, val label: String) {
    EAGER("eager", "连接即加载"),
    LAZY("lazy", "按需延迟发现"),
}

/**
 * 单个 MCP 服务的高级连接与重连策略：
 * 各超时与重连子项为 null 时表示「未单独覆写（unset）」，统一继承客户端默认值并在界面显示浅色默认提示。
 */
@Serializable
data class McpServerAdvancedConfig(
    val toolLoadingMode: McpToolLoadingMode = McpToolLoadingMode.EAGER,
    val connectTimeoutSec: Int? = null,
    val callTimeoutSec: Int? = null,
    val maxReconnectAttempts: Int? = null,
    val reconnectDelaySec: Int? = null,
) {
    val isDefault: Boolean
        get() = toolLoadingMode == McpToolLoadingMode.EAGER &&
            connectTimeoutSec == null &&
            callTimeoutSec == null &&
            maxReconnectAttempts == null &&
            reconnectDelaySec == null

    val effectiveConnectTimeoutSec: Int
        get() = (connectTimeoutSec ?: DEFAULT_CONNECT_TIMEOUT_SEC).coerceIn(MIN_CONNECT_TIMEOUT_SEC, MAX_CONNECT_TIMEOUT_SEC)

    val effectiveCallTimeoutSec: Int
        get() = (callTimeoutSec ?: DEFAULT_CALL_TIMEOUT_SEC).coerceIn(MIN_CALL_TIMEOUT_SEC, MAX_CALL_TIMEOUT_SEC)

    val effectiveMaxReconnectAttempts: Int
        get() = (maxReconnectAttempts ?: DEFAULT_MAX_RECONNECT_ATTEMPTS).coerceIn(0, MAX_RECONNECT_ATTEMPTS)

    val effectiveReconnectDelaySec: Int
        get() = (reconnectDelaySec ?: DEFAULT_RECONNECT_DELAY_SEC).coerceIn(MIN_RECONNECT_DELAY_SEC, MAX_RECONNECT_DELAY_SEC)

    fun normalized(): McpServerAdvancedConfig = McpServerAdvancedConfig(
        toolLoadingMode = toolLoadingMode,
        connectTimeoutSec = connectTimeoutSec?.coerceIn(MIN_CONNECT_TIMEOUT_SEC, MAX_CONNECT_TIMEOUT_SEC),
        callTimeoutSec = callTimeoutSec?.coerceIn(MIN_CALL_TIMEOUT_SEC, MAX_CALL_TIMEOUT_SEC),
        maxReconnectAttempts = maxReconnectAttempts?.coerceIn(0, MAX_RECONNECT_ATTEMPTS),
        reconnectDelaySec = reconnectDelaySec?.coerceIn(MIN_RECONNECT_DELAY_SEC, MAX_RECONNECT_DELAY_SEC),
    )

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_SEC = 15
        const val MIN_CONNECT_TIMEOUT_SEC = 3
        const val MAX_CONNECT_TIMEOUT_SEC = 120

        const val DEFAULT_CALL_TIMEOUT_SEC = 60
        const val MIN_CALL_TIMEOUT_SEC = 5
        const val MAX_CALL_TIMEOUT_SEC = 600

        const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 3
        const val MAX_RECONNECT_ATTEMPTS = 20

        const val DEFAULT_RECONNECT_DELAY_SEC = 5
        const val MIN_RECONNECT_DELAY_SEC = 1
        const val MAX_RECONNECT_DELAY_SEC = 120
    }
}
