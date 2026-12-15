package top.wkbin.taixu.harness.mcp

import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import top.wkbin.taixu.core.model.McpServerAdvancedConfig
import top.wkbin.taixu.core.model.McpToolLoadingMode

/**
 * 透传当前请求所对应的单服务 MCP 高级连接策略，使底层 Transport（Stdio/HTTP）在无需改动接口签名的前提下
 * 读取到 per-server 超时、重连和冷却策略。
 */
internal class McpRequestPolicyContext(
    val config: McpServerAdvancedConfig,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<McpRequestPolicyContext>
}

internal suspend fun currentMcpAdvancedConfig(): McpServerAdvancedConfig? =
    currentCoroutineContext()[McpRequestPolicyContext]?.config

internal fun effectiveMcpConnectTimeoutMs(
    config: McpServerAdvancedConfig?,
    defaultMs: Long,
): Long = config?.connectTimeoutSec?.let {
    it.coerceIn(
        McpServerAdvancedConfig.MIN_CONNECT_TIMEOUT_SEC,
        McpServerAdvancedConfig.MAX_CONNECT_TIMEOUT_SEC,
    ) * 1_000L
} ?: defaultMs

internal fun effectiveMcpCallTimeoutMs(
    config: McpServerAdvancedConfig?,
    defaultMs: Long,
): Long = config?.callTimeoutSec?.let {
    it.coerceIn(
        McpServerAdvancedConfig.MIN_CALL_TIMEOUT_SEC,
        McpServerAdvancedConfig.MAX_CALL_TIMEOUT_SEC,
    ) * 1_000L
} ?: defaultMs

internal fun effectiveMcpTransportCooldownMs(
    config: McpServerAdvancedConfig?,
    defaultMs: Long,
): Long = config?.reconnectDelaySec?.let {
    it.coerceIn(
        McpServerAdvancedConfig.MIN_RECONNECT_DELAY_SEC,
        McpServerAdvancedConfig.MAX_RECONNECT_DELAY_SEC,
    ) * 1_000L
} ?: defaultMs

internal fun effectiveMcpDiscoveryCooldownMs(
    config: McpServerAdvancedConfig?,
    failureStreak: Int,
): Long {
    val explicitDelaySec = config?.reconnectDelaySec
        ?: return mcpDiscoveryCooldownMs(failureStreak)
    val baseMs = explicitDelaySec.coerceIn(
        McpServerAdvancedConfig.MIN_RECONNECT_DELAY_SEC,
        McpServerAdvancedConfig.MAX_RECONNECT_DELAY_SEC,
    ) * 1_000L
    val shift = (failureStreak - 1).coerceIn(0, 10)
    return (baseMs shl shift).coerceAtMost(MCP_DISCOVERY_COOLDOWN_MAX_MS)
}

internal fun shouldSkipEagerMcpDiscovery(
    config: McpServerAdvancedConfig,
    hasFreshCache: Boolean,
): Boolean = config.toolLoadingMode == McpToolLoadingMode.LAZY && !hasFreshCache

internal suspend fun <T> executeMcpWithReconnectRetries(
    config: McpServerAdvancedConfig,
    delayFn: suspend (Long) -> Unit = { delay(it) },
    onRetry: (attempt: Int, maxAttempts: Int, delayMs: Long, error: Throwable) -> Unit = { _, _, _, _ -> },
    block: suspend () -> T,
): T {
    val extraRetries = config.maxReconnectAttempts
        ?.coerceIn(0, McpServerAdvancedConfig.MAX_RECONNECT_ATTEMPTS)
        ?: 0
    val delayMs = config.effectiveReconnectDelaySec * 1_000L
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (attempt >= extraRetries) throw error
            attempt++
            onRetry(attempt, extraRetries, delayMs, error)
            delayFn(delayMs)
        }
    }
}

internal fun OkHttpClient.withMcpAdvancedTimeouts(
    config: McpServerAdvancedConfig?,
    longRunning: Boolean,
    defaultConnectMs: Long,
    defaultCallMs: Long,
): OkHttpClient {
    if (config == null || (config.connectTimeoutSec == null && config.callTimeoutSec == null)) {
        return this
    }
    val connectMs = effectiveMcpConnectTimeoutMs(config, defaultConnectMs)
    val callMs = if (longRunning) {
        effectiveMcpCallTimeoutMs(config, defaultCallMs)
    } else {
        effectiveMcpConnectTimeoutMs(config, defaultConnectMs)
    }
    return newBuilder()
        .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
        .callTimeout(callMs, TimeUnit.MILLISECONDS)
        .build()
}

internal suspend fun <T> mcpCancellableResult(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (throwable: Throwable) {
    Result.failure(throwable)
}

internal fun missingMcpToolMessage(
    serverName: String,
    serverId: String,
    toolName: String,
    visibleTools: List<top.wkbin.taixu.core.model.McpToolInfo>,
): String = buildString {
    append("MCP[$serverName] 没有名为 `$toolName` 的工具。")
    val available = visibleTools.take(12).joinToString("、") { it.name }
    if (available.isNotBlank()) {
        append("可用：$available")
        if (visibleTools.size > 12) append(" 等 ${visibleTools.size} 个")
        append("。")
    }
    append("可用 use_capability(action=\"inspect\", server=\"$serverId\") 查看工具清单与参数。")
}
