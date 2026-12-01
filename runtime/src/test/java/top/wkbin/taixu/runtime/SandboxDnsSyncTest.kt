package top.wkbin.taixu.runtime

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxDnsSyncTest {
    @Test
    fun `filters loopback or invalid addresses and builds resolv conf with fallbacks`() {
        assertFalse(SandboxDnsSync.isUsableAddress("127.0.0.1"))
        assertFalse(SandboxDnsSync.isUsableAddress("0.0.0.0"))
        assertFalse(SandboxDnsSync.isUsableAddress("::1"))
        assertFalse(SandboxDnsSync.isUsableAddress("dns.google"))
        assertTrue(SandboxDnsSync.isUsableAddress("192.168.1.1"))
        assertTrue(SandboxDnsSync.isUsableAddress("2400:3200::1"))

        val (content, chosen) = SandboxDnsSync.buildResolvConfContent(listOf("192.168.1.1", "127.0.0.53"))
        assertEquals(listOf("192.168.1.1", "223.5.5.5", "114.114.114.114", "1.1.1.1"), chosen)
        assertTrue(content.startsWith("nameserver 192.168.1.1\n"))
        assertTrue(content.contains(SandboxDnsSync.OPTIONS_LINE))
    }

    @Test
    fun `skips rewrite when content unchanged and deduplicates no-op network log lines`() {
        val etcDir = Files.createTempDirectory("dns-sync-test-").toFile()
        try {
            assertEquals(DnsSyncOutcome.WRITTEN, SandboxDnsSync.sync(etcDir, context = null))
            val resolv = File(etcDir, "resolv.conf")
            assertTrue(resolv.isFile)
            assertEquals(DnsSyncOutcome.UNCHANGED, SandboxDnsSync.sync(etcDir, context = null))
        } finally {
            etcDir.deleteRecursively()
        }

        val log = DnsSyncLog()
        val first = log.formatLine(DnsSyncOutcome.UNCHANGED, listOf("223.5.5.5"), "empty", DnsSyncSource.NETWORK, 1L)
        val duplicate = log.formatLine(DnsSyncOutcome.UNCHANGED, listOf("223.5.5.5"), "empty", DnsSyncSource.NETWORK, 2L)
        val onStart = log.formatLine(DnsSyncOutcome.UNCHANGED, listOf("223.5.5.5"), "empty", DnsSyncSource.START, 1L)
        val afterWrite = log.formatLine(DnsSyncOutcome.WRITTEN, listOf("223.5.5.5"), "empty", DnsSyncSource.NETWORK, 1L)
        assertNotNull(first)
        assertNull(duplicate)
        assertNotNull(onStart)
        assertNotNull(afterWrite)
    }
}
