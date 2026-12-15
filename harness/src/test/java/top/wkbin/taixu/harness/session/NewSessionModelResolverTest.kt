package top.wkbin.taixu.harness.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupMember

class NewSessionModelResolverTest {
    private val first = AiModelEntity(
        id = "p1",
        name = "DeepSeek",
        provider = "DeepSeek",
        model = "deepseek-chat,deepseek-reasoner",
        isActive = false,
        createdAt = 1L,
    )
    private val active = AiModelEntity(
        id = "p2",
        name = "Claude",
        provider = "Anthropic",
        model = "claude-sonnet-4",
        isActive = true,
        createdAt = 2L,
    )

    @Test
    fun `prefers healthy active model group over single active profile`() {
        val group = ModelGroup(
            id = "g-failover",
            name = "Failover",
            isActive = true,
            members = listOf(ModelGroupMember(modelId = "p1", modelVariant = "deepseek-reasoner", sortOrder = 0)),
        )
        val binding = resolveNewSessionDefaultBinding(group, active, listOf(first, active))
        assertEquals("group:g-failover", binding.modelId)
        assertNull(binding.modelVariant)
    }

    @Test
    fun `falls back from deleted active group members to active profile`() {
        val orphanedGroup = ModelGroup(
            id = "g-dead",
            name = "Orphaned",
            isActive = true,
            members = listOf(ModelGroupMember(modelId = "deleted-profile", sortOrder = 0)),
        )
        val binding = resolveNewSessionDefaultBinding(orphanedGroup, active, listOf(first, active))
        assertEquals("p2", binding.modelId)
        assertEquals("claude-sonnet-4", binding.modelVariant)
    }

    @Test
    fun `falls back to first available profile when no active model exists`() {
        val binding = resolveNewSessionDefaultBinding(null, null, listOf(first))
        assertEquals("p1", binding.modelId)
        assertEquals("deepseek-chat", binding.modelVariant)
    }

    @Test
    fun `returns null binding when repository has no models`() {
        val binding = resolveNewSessionDefaultBinding(null, null, emptyList())
        assertNull(binding.modelId)
        assertNull(binding.modelVariant)
    }
}
