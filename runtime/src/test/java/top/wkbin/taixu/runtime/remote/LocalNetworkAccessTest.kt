package top.wkbin.taixu.runtime.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAccessTest {

    @Test
    fun `extracts host and identifies RFC1918 and link-local URLs as LAN`() {
        assertEquals("192.168.1.10", LocalNetworkAccess.extractHost("http://192.168.1.10:11434/v1"))
        assertEquals("fd00::1", LocalNetworkAccess.extractHost("http://[fd00::1]:8000/sse"))
        assertEquals("10.0.0.5", LocalNetworkAccess.extractHost("10.0.0.5:22"))

        assertTrue(LocalNetworkAccess.isLanEndpoint("http://192.168.1.10:11434/v1"))
        assertTrue(LocalNetworkAccess.isLanEndpoint("http://10.0.0.5:8000/sse"))
        assertTrue(LocalNetworkAccess.isLanEndpoint("https://172.16.4.8:8443/api"))
        assertTrue(LocalNetworkAccess.isLanEndpoint("http://[fd00::1]:8000/sse"))
    }

    @Test
    fun `excludes loopback and public hosts from LAN endpoint check`() {
        assertFalse(LocalNetworkAccess.isLanEndpoint("http://127.0.0.1:8000/sse"))
        assertFalse(LocalNetworkAccess.isLanEndpoint("http://localhost:11434/v1"))
        assertFalse(LocalNetworkAccess.isLanEndpoint("https://api.openai.com/v1"))
        assertFalse(LocalNetworkAccess.isLanEndpoint("https://8.8.8.8/dns-query"))
        assertFalse(LocalNetworkAccess.isLanEndpoint(""))
    }
}
