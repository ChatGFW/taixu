package top.wkbin.taixu.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityAndMcpDiagnosticsTest {

    @Test
    fun `search ranker supports select prefix required plus terms and weighted ranking`() {
        val items = listOf(
            SearchableCapabilityItem("browser", "hook_create_tool", "安装网页 fetch/xhr hook 拦截规则", 1),
            SearchableCapabilityItem("browser", "network_list", "列出已捕获的网络请求", 2),
            SearchableCapabilityItem("host", "app_freeze", "冻结 Android 应用", 3),
        )

        val selected = CapabilitySearchRanker.search("select:hook_create, app_freeze", items)
        assertEquals(listOf("hook_create_tool", "app_freeze"), selected.map { it.name })

        val requiredFiltered = CapabilitySearchRanker.search("+hook network", items)
        assertEquals(listOf("hook_create_tool"), requiredFiltered.map { it.name })

        val weighted = CapabilitySearchRanker.search("network", items)
        assertEquals("network_list", weighted.first().name)
    }

    @Test
    fun `mcp diagnostics classifies lifecycle phases and renders degraded banner`() {
        val cooldown = McpLifecycleDiagnostics.diagnoseError("退避中，12s 后自动重试（timeout）")
        assertEquals(McpLifecyclePhase.COOLDOWN_BACKOFF, cooldown.phase)
        assertTrue(cooldown.recoverable)

        val oauth = McpLifecycleDiagnostics.diagnoseError("HTTP 401 Unauthorized: OAuth token expired")
        assertEquals(McpLifecyclePhase.OAUTH_AUTHENTICATION, oauth.phase)
        assertFalse(oauth.recoverable)

        val handshake = McpLifecycleDiagnostics.diagnoseError("MCP initialize 握手失败: invalid json-rpc frame")
        assertEquals(McpLifecyclePhase.INITIALIZE_HANDSHAKE, handshake.phase)
        assertTrue(handshake.recoverable)

        val banner = McpLifecycleDiagnostics.renderDegradedBanner(
            healthyCount = 2,
            degraded = listOf(McpDegradedServerEntry("github", "GitHub", oauth, "401 Unauthorized")),
        )
        assertNotNull(banner)
        assertTrue(banner!!.contains("phase=oauth_authentication"))
        assertTrue(banner.contains("recoverable=false"))
    }
}
