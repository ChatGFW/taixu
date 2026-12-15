package top.wkbin.taixu.ui.settings

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import top.wkbin.taixu.core.model.McpTransportType

class McpServerJsonImportTest {
    @Test fun `standard and single config preserve custom authentication headers`() {
        val entry = """{"url":"https://example.test/mcp","headers":{"Authorization":"Bearer fake-test-token","X-API-Key":"fake-key"}}"""
        for (raw in listOf(entry, """{"mcpServers":{"web-search":$entry}}""")) {
            val config = parseMcpJson(raw).getOrThrow().single()
            assertEquals("Bearer fake-test-token", config.headers["Authorization"])
            assertEquals("fake-key", config.headers["X-API-Key"])
            assertFalse(config.toExportJsonConfig().contains("fake-test-token"))
            assertFalse(Json.encodeToString(config).contains("fake-key"))
        }
    }

    @Test fun `reject invalid header values and conflicting authentication`() {
        for (headers in listOf("[]", "null", "{\"Authorization\":123}",
            "{\"Authorization\":\"Bearer fake\\r\\nInjected: yes\"}",
            "{\"Host\":\"evil.test\"}", "{\"X-Key\":\"a\",\"x-key\":\"b\"}")) {
            assertTrue(parseMcpJson("""{"url":"https://example.test/mcp","headers":$headers}""").isFailure)
        }
        assertTrue(parseMcpJson("""{"url":"https://example.test/mcp","authMode":"OAUTH","headers":{"authorization":"fake"}}""").isFailure)
    }

    @Test fun `stdio remains compatible`() {
        val config = parseMcpJson("""{"mcpServers":{"local":{"command":"npx","args":["server"],"env":{"KEY":"value"}}}}""").getOrThrow().single()
        assertEquals(listOf("server"), config.args)
        assertEquals(mapOf("KEY" to "value"), config.env)
        assertTrue(config.headers.isEmpty())
    }

    @Test fun `parses codex toml and claude projects mcpServers and scans sandbox dirs`() {
        val toml = """
            [mcp_servers.context7]
            command = "npx"
            args = ["-y", "@upstash/context7-mcp"]
            enabled = true

            [mcp_servers.context7.env]
            NODE_ENV = "production"

            [mcp_servers.remote_api]
            url = "https://mcp.example.test/sse"
            enabled = false

            [mcp_servers.remote_api.http_headers]
            X-Token = "test-value"
        """.trimIndent()
        val codexList = parseMcpImport(toml).getOrThrow()
        assertEquals(2, codexList.size)
        assertEquals(McpTransportType.STDIO, codexList[0].transportType)
        assertEquals(mapOf("NODE_ENV" to "production"), codexList[0].env)
        assertEquals(McpTransportType.SSE, codexList[1].transportType)
        assertFalse(codexList[1].isEnabled)
        assertEquals("test-value", codexList[1].headers["X-Token"])

        val claudeJson = """
            {
              "projects": {
                "/workspace": {
                  "mcpServers": {
                    "proj_srv": { "httpUrl": "https://proj.example.test/mcp" }
                  }
                }
              }
            }
        """.trimIndent()
        val claudeList = parseMcpImport(claudeJson).getOrThrow()
        assertEquals("https://proj.example.test/mcp", claudeList.single().serverUrl)

        val sandboxRoot = Files.createTempDirectory("taixu-mcp-scan").toFile()
        try {
            val homeDir = File(sandboxRoot, "home").apply { mkdirs() }
            File(homeDir, ".codex/config.toml").apply {
                parentFile?.mkdirs()
                writeText(toml)
            }
            File(homeDir, ".claude.json").writeText(claudeJson)
            val discovered = SandboxMcpConfigScanner.scanDirectories(homeDirs = listOf(homeDir), workspaceDir = null)
            assertEquals(2, discovered.size)
            assertTrue(discovered.any { it.sourceLabel.contains("Codex") })
            assertTrue(discovered.any { it.sourceLabel.contains("Claude Code") })
        } finally {
            sandboxRoot.deleteRecursively()
        }
    }
}
