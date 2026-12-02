package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds
import top.wkbin.taixu.core.model.ModelGroupMember

class ChatModelGroupSupportTest {

    private val gateway = AiModelEntity(
        id = "gw",
        name = "聚合网关",
        provider = "OpenRouter",
        model = "claude-sonnet-4,gpt-4o",
        isActive = false,
        createdAt = 1L,
        contextTokens = 200_000,
    )
    private val deepseek = AiModelEntity(
        id = "ds",
        name = "DeepSeek",
        provider = "DeepSeek",
        model = "deepseek-chat",
        isActive = true,
        createdAt = 2L,
        contextTokens = 128_000,
    )

    @Test
    fun `session bound to model group projects group identity and primary member capabilities`() {
        val group = ModelGroup(
            id = "g-main",
            name = "编程主力",
            members = listOf(
                ModelGroupMember("gw", "gpt-4o", sortOrder = 0, enabled = true),
                ModelGroupMember("ds", null, sortOrder = 1, enabled = true),
            ),
        )
        val session = HarnessSessionEntity(
            id = "s1",
            title = "对话",
            createdAt = 1L,
            updatedAt = 1L,
            modelId = ModelGroupIds.encode("g-main"),
        )

        val effective = resolveEffectiveSessionModel(listOf(gateway, deepseek), listOf(group), session)
        requireNotNull(effective)
        assertEquals("group:g-main", effective.id)
        assertEquals("编程主力", effective.name)
        assertEquals("gpt-4o", effective.model)
        assertEquals(200_000, effective.contextTokens)
        assertEquals("gpt-4o → deepseek-chat", formatGroupChainSubtitle(group, mapOf("gw" to gateway, "ds" to deepseek)))
        assertEquals("gw", resolveUnderlyingProfileForReasoning(listOf(gateway, deepseek), listOf(group), session.modelId)?.id)
    }

    @Test
    fun `unbound session prefers globally active group over single active profile`() {
        val activeGroup = ModelGroup(
            id = "g-default",
            name = "全局容灾组",
            isActive = true,
            members = listOf(ModelGroupMember("gw", "claude-sonnet-4", sortOrder = 0)),
        )
        val effective = resolveEffectiveSessionModel(listOf(gateway, deepseek), listOf(activeGroup), null)
        requireNotNull(effective)
        assertEquals("group:g-default", effective.id)
        assertEquals("claude-sonnet-4", effective.model)

        val deletedRefSession = HarnessSessionEntity(
            id = "s2", title = "孤儿绑定", createdAt = 1L, updatedAt = 1L, modelId = "group:missing",
        )
        assertNull(resolveEffectiveSessionModel(listOf(gateway, deepseek), listOf(activeGroup), deletedRefSession))
    }
}
