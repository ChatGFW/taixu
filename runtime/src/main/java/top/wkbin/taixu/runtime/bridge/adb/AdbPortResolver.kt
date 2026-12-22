package top.wkbin.taixu.runtime.bridge.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** 一次五级寻端口连接尝试的诊断摘要（不含具体端口号或敏感凭据）。 */
data class AdbConnectAttemptSummary(
    val triedCount: Int,
    val scanned: Boolean,
    val scanOpen: Int,
    val scanAdb: Int,
    val tlsRetried: Boolean,
)

/**
 * 无线 ADB 五级寻端口编排器（对照 Mika `AdbConnectPort` 适配）：
 * 1. 用户显式指定的端口（跳过 NIO 扫描）；
 * 2. 上次成功连上的缓存端口；
 * 3. 只读系统属性 `service.adb.tls.port`；
 * 4. mDNS `_adb-tls-connect._tcp` 发现的端点；
 * 5. 本机临时端口 NIO 分段非阻塞扫描兜底（跳过已试端口与配对端口）。
 *
 * 遇 TLS/SSL 握手拒接时先间隔 [tlsRetryDelayMs] 同端口重试一次（兼容部分 ROM 首个 TLS 握手被抢接）。
 */
class AdbPortResolver(
    private val localHost: String = "127.0.0.1",
    private val tlsRetryDelayMs: Long = 300L,
    private val scan: AdbLocalPortScan? = null,
    private val onSummary: (AdbConnectAttemptSummary) -> Unit = {},
) {
    suspend fun <T> resolveAndConnect(
        explicitPort: Int?,
        savedPort: Int?,
        systemPropertyPort: Int?,
        mdnsEndpoints: List<AdbScanEndpoint>,
        pairingPorts: Set<Int>,
        connectAttempt: suspend (AdbScanEndpoint) -> T,
    ): T {
        val triedEndpoints = LinkedHashSet<AdbScanEndpoint>()
        val triedPorts = HashSet<Int>(pairingPorts)
        var scanResult: AdbScanResult? = null
        var tlsRetried = false
        var lastError: Throwable? = null

        val orderedSources: List<suspend () -> List<AdbScanEndpoint>> = listOf(
            { listOfNotNull(explicitPort?.takeIf { it in VALID_PORT_RANGE }?.let { AdbScanEndpoint(localHost, it) }) },
            { listOfNotNull(systemPropertyPort?.takeIf { it in VALID_PORT_RANGE && it !in pairingPorts }?.let { AdbScanEndpoint(localHost, it) }) },
            { mdnsEndpoints.filter { it.port in VALID_PORT_RANGE && it.port !in pairingPorts } },
            { listOfNotNull(savedPort?.takeIf { it in VALID_PORT_RANGE && it !in pairingPorts }?.let { AdbScanEndpoint(localHost, it) }) },
            {
                if (scan == null || (explicitPort != null && explicitPort in VALID_PORT_RANGE)) {
                    emptyList()
                } else {
                    scan.scan(triedPorts).also { scanResult = it }.endpoints
                }
            },
        )

        try {
            for (source in orderedSources) {
                val endpoints = try {
                    source()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    emptyList()
                }
                for (endpoint in endpoints) {
                    if (endpoint.port !in VALID_PORT_RANGE || !triedEndpoints.add(endpoint)) continue
                    triedPorts += endpoint.port
                    var retriedThisEndpoint = false
                    while (true) {
                        try {
                            return connectAttempt(endpoint)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            lastError = error
                            if (!retriedThisEndpoint && isTlsHandshakeFailure(error)) {
                                retriedThisEndpoint = true
                                tlsRetried = true
                                delay(tlsRetryDelayMs)
                                continue
                            }
                            break
                        }
                    }
                }
            }
            throw lastError ?: IllegalStateException(
                "未发现无线调试连接端口，请确认系统「无线调试」已开启，或手动填入 5 位连接端口",
            )
        } finally {
            onSummary(
                AdbConnectAttemptSummary(
                    triedCount = triedEndpoints.size,
                    scanned = scanResult != null,
                    scanOpen = scanResult?.openCount ?: 0,
                    scanAdb = scanResult?.adbCount ?: 0,
                    tlsRetried = tlsRetried,
                ),
            )
        }
    }

    companion object {
        val VALID_PORT_RANGE = 1024..65535

        /** 判定异常是否属于 TLS/SSL 握手错误，适合短延迟同端口重试一次。 */
        fun isTlsHandshakeFailure(throwable: Throwable): Boolean {
            var cursor: Throwable? = throwable
            var depth = 0
            while (cursor != null && depth < 3) {
                val msg = cursor.message.orEmpty().lowercase()
                if ("ssl" in msg || "tls" in msg || "handshake" in msg || "unauthorized" in msg) {
                    return true
                }
                cursor = cursor.cause
                depth++
            }
            return false
        }
    }
}

/** 面向无无线调试入口机型（如华为 EMUI / HarmonyOS）的电脑 USB 引导与端口解析辅助。 */
object AdbUsbFallbackHelper {
    const val DEFAULT_TCPIP_PORT = 5555

    /** 电脑 USB 调试开启后执行，可打开手机本地 `127.0.0.1:5555` ADB 端口（重启前有效）。 */
    const val USB_TCPIP_COMMAND = "adb tcpip 5555"

    /** 支持直接输入端口号（如 `38451`）或整段复制的 `IP:端口`（如 `192.168.1.9:38451`）。 */
    fun parsePortInput(raw: String?): Int? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val portPart = cleaned.substringAfterLast(':').trim()
        return portPart.toIntOrNull()?.takeIf { it in 1..65535 }
    }
}
