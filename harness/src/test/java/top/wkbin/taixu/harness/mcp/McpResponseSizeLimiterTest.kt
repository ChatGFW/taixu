package top.wkbin.taixu.harness.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class McpResponseSizeLimiterTest {

    @Test
    fun smallResponseReturnsInlinePayload() {
        val text = """{"jsonrpc":"2.0","id":"1","result":{"status":"ok"}}"""
        val input = ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))

        val result = McpResponseSizeLimiter.readBounded(
            input = input,
            maxInlineBytes = 1024,
            maxSpillBytes = 4096,
        )

        assertTrue(result is McpResponseSizeLimiter.Payload.Inline)
        val inline = result as McpResponseSizeLimiter.Payload.Inline
        assertEquals(text, inline.text)
        assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), inline.bytes)
    }

    @Test
    fun mediumResponseSpillsToDiskWithPreview() {
        val tempDir = File.createTempFile("mcp_test_dir_", "").apply {
            delete()
            mkdirs()
        }
        try {
            val largeText = "A".repeat(2000)
            val input = ByteArrayInputStream(largeText.toByteArray(Charsets.UTF_8))

            val result = McpResponseSizeLimiter.readBounded(
                input = input,
                maxInlineBytes = 500,
                maxSpillBytes = 3000,
                spillDirectory = tempDir,
            )

            assertTrue("Expected Spilled payload, was $result", result is McpResponseSizeLimiter.Payload.Spilled)
            val spilled = result as McpResponseSizeLimiter.Payload.Spilled
            assertEquals(2000L, spilled.totalBytes)
            assertTrue(spilled.file.exists())
            assertEquals(2000L, spilled.file.length())
            assertTrue(spilled.previewText.startsWith("AAAAA"))
            assertTrue(spilled.formatForToolResult().contains("已自动流式转存至文件"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun giantResponseTriggersCircuitBreaker() {
        val giantData = ByteArray(10_000) { 1 }
        val input = ByteArrayInputStream(giantData)

        val result = McpResponseSizeLimiter.readBounded(
            input = input,
            maxInlineBytes = 500,
            maxSpillBytes = 2000,
        )

        assertTrue("Expected CircuitBroken payload, was $result", result is McpResponseSizeLimiter.Payload.CircuitBroken)
        val breaker = result as McpResponseSizeLimiter.Payload.CircuitBroken
        assertTrue(breaker.formatErrorMessage().contains("熔断拦截"))
    }

    @Test
    fun unusableSpillDirectoryReturnsSpillUnavailableInsteadOfThrowing() {
        // 传入一个普通文件充当"目录"：mkdirs 必然失败。
        // 落盘不可用是本机环境问题而非「响应过大」，必须返回 SpillUnavailable
        // 而不是 CircuitBroken，否则配置错误会被伪装成服务端问题误导重试决策
        val notADirectory = File.createTempFile("mcp_test_not_a_dir_", ".txt")
        try {
            val input = ByteArrayInputStream("A".repeat(1000).toByteArray(Charsets.UTF_8))
            val result = McpResponseSizeLimiter.readBounded(
                input = input,
                maxInlineBytes = 200,
                maxSpillBytes = 2000,
                spillDirectory = notADirectory,
            )

            assertTrue("Expected SpillUnavailable payload, was $result", result is McpResponseSizeLimiter.Payload.SpillUnavailable)
            val unavailable = result as McpResponseSizeLimiter.Payload.SpillUnavailable
            assertTrue(unavailable.formatErrorMessage().contains("转存失败"))
            assertTrue(unavailable.formatErrorMessage().contains("本机"))
        } finally {
            notADirectory.delete()
        }
    }

    @Test
    fun cleanupSpillsDoesNotDeleteForeignFiles() {
        val tempDir = File.createTempFile("mcp_test_dir_foreign_", "").apply {
            delete()
            mkdirs()
        }
        try {
            val foreignFile = File(tempDir, "user_precious_data.txt").apply {
                writeText("important")
                setLastModified(System.currentTimeMillis() - 48 * 60 * 60 * 1000L)
            }
            val staleSpillFile = File(tempDir, "mcp_spill_old.txt").apply {
                writeText("old spill")
                setLastModified(System.currentTimeMillis() - 48 * 60 * 60 * 1000L)
            }

            val input = ByteArrayInputStream("A".repeat(1000).toByteArray(Charsets.UTF_8))
            val result = McpResponseSizeLimiter.readBounded(
                input = input,
                maxInlineBytes = 200,
                maxSpillBytes = 2000,
                spillDirectory = tempDir,
            )

            assertTrue(result is McpResponseSizeLimiter.Payload.Spilled)
            assertTrue("Foreign user file must NOT be deleted", foreignFile.exists())
            assertTrue("Stale spill file starting with prefix should be cleaned up", !staleSpillFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun quotaCleanupStopsOnceEnoughBytesHaveBeenReclaimed() {
        val dir = java.nio.file.Files.createTempDirectory("mcp_quota_").toFile()
        try {
            val now = System.currentTimeMillis()
            val files = (0..2).map { index ->
                File(dir, "mcp_spill_$index.txt").apply {
                    java.io.RandomAccessFile(this, "rw").use { it.setLength(24L * 1024 * 1024) }
                    setLastModified(now - (3 - index) * 1000L)
                }
            }
            val result = McpResponseSizeLimiter.readBounded(
                ByteArrayInputStream(ByteArray(1000)), maxInlineBytes = 100,
                maxSpillBytes = 2000, spillDirectory = dir,
            )
            assertTrue(result is McpResponseSizeLimiter.Payload.Spilled)
            assertTrue(!files[0].exists())
            assertTrue(files[1].exists())
            assertTrue(files[2].exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun spilledPayloadRedactsSecretsBeforeWritingToDisk() {
        val dir = java.nio.file.Files.createTempDirectory("mcp_redact_").toFile()
        try {
            val secretToken = "sk-proj-abcdefghijklmnopqrstuvwxyz123456"
            val customSecret = "my-custom-mcp-secret-999"
            val raw = "header api_key=\"$secretToken\" env=$customSecret " + "padding ".repeat(300) + " tail=$secretToken"
            val result = McpResponseSizeLimiter.readBounded(
                input = ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)),
                maxInlineBytes = 256,
                maxSpillBytes = 16_384,
                spillDirectory = dir,
                secretValues = listOf(customSecret),
            )
            assertTrue(result is McpResponseSizeLimiter.Payload.Spilled)
            val spilled = result as McpResponseSizeLimiter.Payload.Spilled
            val diskText = spilled.file.readText(Charsets.UTF_8)
            assertTrue("预览必须脱敏", !spilled.previewText.contains(secretToken) && !spilled.previewText.contains(customSecret))
            assertTrue("落盘正文必须脱敏", !diskText.contains(secretToken) && !diskText.contains(customSecret))
            assertTrue("落盘正文应保留非敏感内容与脱敏标记", diskText.contains("[REDACTED]") && diskText.contains("padding"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
