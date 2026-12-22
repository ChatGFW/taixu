package top.wkbin.taixu.runtime.bridge.adb

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbPortResolverTest {

    @Test
    fun `parseRange parses valid linux ephemeral range and falls back on bad input`() {
        assertEquals(32768..60999, AdbLocalPortScan.parseRange("32768\t60999\n"))
        assertEquals(AdbLocalPortScan.FALLBACK_RANGE, AdbLocalPortScan.parseRange("bad"))
        assertEquals(AdbLocalPortScan.FALLBACK_RANGE, AdbLocalPortScan.parseRange("80 90"))
        assertEquals(AdbLocalPortScan.FALLBACK_RANGE, AdbLocalPortScan.parseRange("50000 40000"))
    }

    @Test
    fun `local port scan stops after first matching batch and skips excluded and own ports`() = runBlocking {
        OwnListeningPorts.add(30010)
        try {
            val seenSkips = mutableListOf<Set<Int>>()
            val batches = mutableListOf<IntRange>()
            val scanner = object : AdbLocalPortScanner {
                override suspend fun openPorts(host: String, ports: IntRange, skip: Set<Int>, budgetMs: Long): List<Int> {
                    batches += ports
                    seenSkips += skip
                    return listOf(30020).filter { it in ports && it !in skip }
                }

                override fun speaksAdbTls(host: String, port: Int, timeoutMs: Int): Boolean = port == 30020
            }
            val scan = AdbLocalPortScan(
                scanner = scanner,
                hosts = { listOf("127.0.0.1", "192.168.1.2") },
                range = { 30000..35000 },
            )
            val result = scan.scan(skip = setOf(30005))
            assertEquals(listOf(AdbScanEndpoint("127.0.0.1", 30020)), result.endpoints)
            assertEquals(1, batches.size)
            assertTrue(30005 in seenSkips.first())
            assertTrue(30010 in seenSkips.first())
        } finally {
            OwnListeningPorts.remove(30010)
        }
    }

    @Test
    fun `cnxn probe frame and stls header detection match ADB wire format`() {
        val frame = NioAdbPortScanner.encodeCnxnProbe()
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(NioAdbPortScanner.CMD_CNXN, buf.int)
        buf.int // version
        buf.int // max payload
        val payloadLen = buf.int
        buf.int // crc
        val magic = buf.int
        assertEquals(NioAdbPortScanner.CMD_CNXN xor -1, magic)
        assertEquals(7, payloadLen)
        assertEquals(24 + payloadLen, frame.size)

        val stlsHeader = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(NioAdbPortScanner.CMD_STLS).array()
        assertTrue(NioAdbPortScanner.isStlsCommand(stlsHeader))
        assertFalse(NioAdbPortScanner.isStlsCommand(byteArrayOf(1, 2, 3, 4)))
        assertFalse(NioAdbPortScanner.isStlsCommand(byteArrayOf(1, 2)))
    }

    @Test
    fun `resolver retries transient TLS failure once and falls through 5 levels`() = runBlocking {
        var summary: AdbConnectAttemptSummary? = null
        val attempted = mutableListOf<Int>()
        val scan = AdbLocalPortScan(
            scanner = object : AdbLocalPortScanner {
                override suspend fun openPorts(host: String, ports: IntRange, skip: Set<Int>, budgetMs: Long) =
                    if (41000 in ports && 41000 !in skip) listOf(41000) else emptyList()
                override fun speaksAdbTls(host: String, port: Int, timeoutMs: Int) = port == 41000
            },
            hosts = { listOf("127.0.0.1") },
            range = { 40990..41010 },
        )
        val resolver = AdbPortResolver(
            tlsRetryDelayMs = 1L,
            scan = scan,
            onSummary = { summary = it },
        )

        val connected = resolver.resolveAndConnect(
            explicitPort = null,
            savedPort = 35001,
            systemPropertyPort = 35002,
            mdnsEndpoints = listOf(AdbScanEndpoint("127.0.0.1", 35003)),
            pairingPorts = setOf(35002),
        ) { ep ->
            attempted += ep.port
            if (ep.port == 35001 && attempted.count { it == 35001 } == 1) {
                throw IOException("SSL handshake aborted")
            }
            if (ep.port != 41000) throw IOException("refused")
            "ok:${ep.port}"
        }
        assertEquals("ok:41000", connected)
        assertEquals(listOf(35003, 35001, 35001, 41000), attempted)
        assertTrue(summary!!.tlsRetried)
        assertTrue(summary!!.scanned)
        assertEquals(1, summary!!.scanAdb)
    }

    @Test
    fun `nio scanner rejects unowned RFC1918 LAN addresses`() {
        val scanner = NioAdbPortScanner()
        val unowned = java.net.InetAddress.getByName("198.51.100.42")
        assertFalse(scanner.isOwnedInterfaceAddress(unowned))
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        assertTrue(loopback.isLoopbackAddress)
    }

    @Test
    fun `explicit port skips scan and USB helper parses IP-port input`() = runBlocking {
        var scanned = false
        val scan = AdbLocalPortScan(
            scanner = object : AdbLocalPortScanner {
                override suspend fun openPorts(host: String, ports: IntRange, skip: Set<Int>, budgetMs: Long): List<Int> {
                    scanned = true
                    return emptyList()
                }
                override fun speaksAdbTls(host: String, port: Int, timeoutMs: Int) = false
            },
            hosts = { listOf("127.0.0.1") },
        )
        val resolver = AdbPortResolver(scan = scan)
        val res = resolver.resolveAndConnect(
            explicitPort = 38451,
            savedPort = null,
            systemPropertyPort = null,
            mdnsEndpoints = emptyList(),
            pairingPorts = emptySet(),
        ) { it.port }
        assertEquals(38451, res)
        assertFalse(scanned)

        assertEquals(41235, AdbUsbFallbackHelper.parsePortInput("192.168.1.9:41235"))
        assertEquals(5555, AdbUsbFallbackHelper.parsePortInput(" 5555 "))
        assertNull(AdbUsbFallbackHelper.parsePortInput("not-a-port"))
    }
}
