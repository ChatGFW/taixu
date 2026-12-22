package top.wkbin.taixu.runtime.bridge.adb

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

data class AdbScanEndpoint(val host: String, val port: Int)

/** 应用自身正在本机监听的端口（如 OAuth 回调 / 本地代理），扫描无线调试端口时跳过。 */
object OwnListeningPorts {
    private val ports = ConcurrentHashMap.newKeySet<Int>()
    fun add(port: Int) { ports += port }
    fun remove(port: Int) { ports -= port }
    fun snapshot(): Set<Int> = ports.toSet()
}

interface AdbLocalPortScanner {
    suspend fun openPorts(host: String, ports: IntRange, skip: Set<Int>, budgetMs: Long): List<Int>
    fun speaksAdbTls(host: String, port: Int, timeoutMs: Int): Boolean
}

data class AdbScanResult(val endpoints: List<AdbScanEndpoint>, val openCount: Int, val adbCount: Int)

/**
 * 无线调试端口兜底扫描器（对照 Mika `LocalPortScan` 适配）：
 * 按 [PORT_BATCH_SIZE] 分段非阻塞扫描本机临时端口范围，每段扫完立刻发送 ADB `CNXN` 探测帧，
 * 识别到回应 `STLS` 的端口即刻早停。仅扫描本机地址，不触碰局域网其他设备。
 */
class AdbLocalPortScan(
    private val scanner: AdbLocalPortScanner,
    private val hosts: () -> List<String>,
    private val range: () -> IntRange = { readLocalPortRange() },
    private val ownPorts: () -> Set<Int> = OwnListeningPorts::snapshot,
    private val budgetMs: Long = 10_000L,
    private val probeTimeoutMs: Int = 1_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun scan(skip: Set<Int>): AdbScanResult {
        val deadline = now() + budgetMs
        val ports = range()
        val excluded = skip + ownPorts()
        val found = ArrayList<AdbScanEndpoint>()
        var openCount = 0
        hosts@ for (host in hosts().distinct()) {
            var first = ports.first
            while (first <= ports.last) {
                val left = deadline - now()
                if (left <= 0L) break@hosts
                val last = (first.toLong() + PORT_BATCH_SIZE - 1).coerceAtMost(ports.last.toLong()).toInt()
                val opened = scanner.openPorts(host, first..last, excluded, left)
                openCount += opened.size
                for (port in opened) {
                    currentCoroutineContext().ensureActive()
                    val leftForProbe = deadline - now()
                    if (leftForProbe <= 0L) break@hosts
                    val cappedTimeout = minOf(probeTimeoutMs, leftForProbe.toInt().coerceAtLeast(1))
                    if (scanner.speaksAdbTls(host, port, cappedTimeout)) {
                        found += AdbScanEndpoint(host, port)
                    }
                }
                if (found.isNotEmpty()) break@hosts
                if (last == ports.last) break
                first = last + 1
            }
        }
        return AdbScanResult(found, openCount, found.size)
    }

    companion object {
        const val PORT_BATCH_SIZE = 1_024
        val FALLBACK_RANGE = 30_000..65_535

        fun readLocalPortRange(): IntRange =
            runCatching { parseRange(File("/proc/sys/net/ipv4/ip_local_port_range").readText()) }
                .getOrDefault(FALLBACK_RANGE)

        fun parseRange(text: String?): IntRange {
            val nums = text?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() } ?: return FALLBACK_RANGE
            if (nums.size != 2) return FALLBACK_RANGE
            val (lo, hi) = nums
            return if (lo in 1024..65_535 && hi in lo..65_535) lo..hi else FALLBACK_RANGE
        }
    }
}

/** 基于 `java.nio.channels.Selector` 的本机非阻塞端口扫描器。 */
class NioAdbPortScanner(
    private val concurrency: Int = 200,
    private val connectTimeoutMs: Long = 150L,
) : AdbLocalPortScanner {
    override suspend fun openPorts(host: String, ports: IntRange, skip: Set<Int>, budgetMs: Long): List<Int> =
        withContext(Dispatchers.IO) {
            val address = resolveLocalAddress(host) ?: return@withContext emptyList()
            val ctx = currentCoroutineContext()
            sweep(address, ports, skip, System.currentTimeMillis() + budgetMs) { ctx.isActive }
        }

    private fun sweep(
        addr: InetAddress,
        ports: IntRange,
        skip: Set<Int>,
        deadline: Long,
        active: () -> Boolean,
    ): List<Int> {
        val open = TreeSet<Int>()
        val next = ports.iterator()
        Selector.open().use { selector ->
            val startedAt = HashMap<SelectionKey, Long>()
            try {
                while ((next.hasNext() || startedAt.isNotEmpty()) && System.currentTimeMillis() < deadline && active()) {
                    while (next.hasNext() && startedAt.size < concurrency) {
                        val port = next.nextInt()
                        if (port in skip) continue
                        val ch = SocketChannel.open()
                        try {
                            ch.configureBlocking(false)
                            if (ch.connect(InetSocketAddress(addr, port))) {
                                if (!selfConnected(ch, port)) open += port
                                ch.close()
                            } else {
                                startedAt[ch.register(selector, SelectionKey.OP_CONNECT, port)] = System.currentTimeMillis()
                            }
                        } catch (t: Throwable) {
                            runCatching { ch.close() }
                            if (t is CancellationException) throw t
                        }
                    }
                    selector.select(SELECT_WAIT_MS)
                    val selected = selector.selectedKeys().iterator()
                    while (selected.hasNext()) {
                        val key = selected.next()
                        selected.remove()
                        val ch = key.channel() as SocketChannel
                        val port = key.attachment() as Int
                        val ok = try { ch.finishConnect() } catch (_: IOException) { false }
                        if (ok && !selfConnected(ch, port)) open += port
                        startedAt.remove(key)
                        key.cancel()
                        ch.close()
                    }
                    val now = System.currentTimeMillis()
                    val expired = startedAt.filterValues { now - it > connectTimeoutMs }.keys.toList()
                    for (key in expired) {
                        startedAt.remove(key)
                        key.cancel()
                        runCatching { key.channel().close() }
                    }
                }
            } finally {
                for (key in startedAt.keys) runCatching { key.channel().close() }
            }
        }
        return open.toList()
    }

    private fun selfConnected(ch: SocketChannel, port: Int): Boolean = runCatching {
        val socket = ch.socket()
        socket.localPort == port && socket.localAddress == socket.inetAddress
    }.getOrDefault(false)

    override fun speaksAdbTls(host: String, port: Int, timeoutMs: Int): Boolean = try {
        val address = resolveLocalAddress(host) ?: return false
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, port), timeoutMs)
            if (socket.localPort == port && socket.localAddress == socket.inetAddress) return false
            socket.soTimeout = timeoutMs
            socket.getOutputStream().apply {
                write(encodeCnxnProbe())
                flush()
            }
            val header = ByteArray(4)
            DataInputStream(socket.getInputStream()).readFully(header)
            isStlsCommand(header)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun resolveLocalAddress(host: String): InetAddress? = runCatching {
        val addr = InetAddress.getByName(host)
        if (addr.isLoopbackAddress || isOwnedInterfaceAddress(addr)) addr else null
    }.getOrNull()

    internal fun isOwnedInterfaceAddress(addr: InetAddress): Boolean = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return false
        while (ifaces.hasMoreElements()) {
            val addrs = ifaces.nextElement().inetAddresses
            while (addrs.hasMoreElements()) {
                if (addrs.nextElement() == addr) return true
            }
        }
        false
    }.getOrDefault(false)

    companion object {
        private const val SELECT_WAIT_MS = 20L
        internal const val CMD_CNXN = 0x4e584e43 // "CNXN" little-endian
        internal const val CMD_STLS = 0x534c5453 // "STLS" little-endian
        private const val ADB_VERSION = 0x01000000
        private const val ADB_MAX_PAYLOAD = 1_048_576
        private val HOST_BANNER = "host::\u0000".toByteArray(Charsets.US_ASCII)

        /** 构造标准 24 字节头 + payload 的 ADB CNXN 探测帧（小端序）。 */
        internal fun encodeCnxnProbe(payload: ByteArray = HOST_BANNER): ByteArray {
            val crc = payload.sumOf { it.toInt() and 0xff }
            val buf = ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(CMD_CNXN)
            buf.putInt(ADB_VERSION)
            buf.putInt(ADB_MAX_PAYLOAD)
            buf.putInt(payload.size)
            buf.putInt(crc)
            buf.putInt(CMD_CNXN xor -1)
            buf.put(payload)
            return buf.array()
        }

        /** 检查响应前 4 字节（小端序）是否为 ADB TLS 握手邀请 `STLS`。 */
        internal fun isStlsCommand(header: ByteArray): Boolean {
            if (header.size < 4) return false
            val cmd = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            return cmd == CMD_STLS
        }
    }
}
