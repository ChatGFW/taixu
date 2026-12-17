package top.wkbin.taixu.harness

import org.junit.Assert.assertEquals
import org.junit.Test
import top.wkbin.taixu.core.model.McpToolInfo

class McpToolMountResolverMonotonicTest {

    private fun tool(serverId: String, name: String) =
        McpToolInfo(serverId = serverId, serverName = "srv-$serverId", name = name, description = "")

    @Test
    fun `revoked tools are removed immediately while retained tools preserve prefix order`() {
        val initial = listOf(tool("s1", "alpha"), tool("s1", "beta"))
        // beta 被撤销或禁用后必须立即从有效挂载目录移除；alpha 保留前缀位并同步新描述，gamma 追加在末尾
        val updatedAlpha = tool("s1", "alpha").copy(description = "updated")
        val nextCandidates = listOf(updatedAlpha, tool("s2", "gamma"))

        val merged = mergeSessionMountedTools(initial, nextCandidates)
        assertEquals(
            listOf("s1/alpha", "s2/gamma"),
            merged.map { "${it.serverId}/${it.name}" },
        )
        assertEquals("updated", merged.first().description)
    }

    @Test
    fun `empty candidate clears mounted tools when access is revoked`() {
        val initial = listOf(tool("s1", "alpha"))
        val merged = mergeSessionMountedTools(initial, emptyList())
        assertEquals(emptyList<McpToolInfo>(), merged)
    }
}
