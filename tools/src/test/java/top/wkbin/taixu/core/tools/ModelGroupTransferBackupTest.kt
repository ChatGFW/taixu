package top.wkbin.taixu.core.tools

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.AiModelRepository
import top.wkbin.taixu.core.database.BackupRecordPolicy
import top.wkbin.taixu.core.database.repository.ModelGroupRepository
import top.wkbin.taixu.core.model.AiProfileImportMode
import top.wkbin.taixu.core.model.BackupRecords
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupMember

class ModelGroupTransferBackupTest {

    private class MemoryModels : AiModelRepository {
        private val flow = MutableStateFlow<List<AiModelEntity>>(emptyList())
        override fun observeAll(): Flow<List<AiModelEntity>> = flow
        override suspend fun findById(id: String): AiModelEntity? = flow.value.firstOrNull { it.id == id }
        override suspend fun activeModel(): AiModelEntity? = flow.value.firstOrNull { it.isActive }
        override suspend fun upsert(model: AiModelEntity) {
            flow.value = flow.value.filterNot { it.id == model.id } + model
        }
        override suspend fun importBatch(expected: List<AiModelEntity>, models: List<AiModelEntity>) {
            check(flow.value.associateBy { it.id } == expected.associateBy { it.id })
            val incoming = models.associateBy { it.id }
            flow.value = flow.value.filterNot { it.id in incoming } + models
        }
        override suspend fun clearActive() { flow.value = flow.value.map { it.copy(isActive = false) } }
        override suspend fun setActive(id: String) { flow.value = flow.value.map { it.copy(isActive = it.id == id) } }
        override suspend fun activate(id: String) { setActive(id) }
        override suspend fun updateReasoning(id: String, mode: String?, effort: String?) = Unit
        override suspend fun delete(id: String) { flow.value = flow.value.filterNot { it.id == id } }
    }

    private class MemoryGroups : ModelGroupRepository {
        private val flow = MutableStateFlow<List<ModelGroup>>(emptyList())
        override fun observeGroups(): Flow<List<ModelGroup>> = flow
        override suspend fun listGroups(): List<ModelGroup> = flow.value
        override suspend fun findGroup(id: String): ModelGroup? = flow.value.firstOrNull { it.id == id }
        override suspend fun activeGroup(): ModelGroup? = flow.value.firstOrNull { it.isActive }
        override suspend fun saveGroup(group: ModelGroup) {
            flow.value = flow.value.filterNot { it.id == group.id } + group
        }
        override suspend fun deleteGroup(id: String) { flow.value = flow.value.filterNot { it.id == id } }
        override suspend fun activateGroup(id: String) { flow.value = flow.value.map { it.copy(isActive = it.id == id) } }
        override suspend fun clearActiveGroup() { flow.value = flow.value.map { it.copy(isActive = false) } }
        override suspend fun removeMemberReferences(modelId: String) {
            flow.value = flow.value.map { g -> g.copy(members = g.members.filterNot { it.modelId == modelId }) }
        }
    }

    private class MemoryCredentialStore : ModelCredentialStore {
        private val map = mutableMapOf<String, List<String>>()
        override suspend fun readModelApiKeys(secretRef: String): List<String> = map[secretRef].orEmpty()
        override suspend fun setModelApiKeys(secretRef: String, values: List<String>) { map[secretRef] = values }
        override suspend fun removeModelApiKey(secretRef: String) { map.remove(secretRef) }
    }

    @Test
    fun `exportAll and COPY import preserve model groups with remapped member profile IDs`() = runBlocking {
        val srcModels = MemoryModels()
        val srcGroups = MemoryGroups()
        val srcCreds = MemoryCredentialStore()
        srcCreds.setModelApiKeys("s1", listOf("sk-1"))
        srcCreds.setModelApiKeys("s2", listOf("sk-2"))

        srcModels.upsert(
            AiModelEntity(
                id = "orig-claude", name = "Claude", provider = "Anthropic",
                model = "claude-sonnet-4,claude-opus-4", baseUrl = "https://api.anthropic.com",
                secretRef = "s1", apiKeyCount = 1, isActive = true, createdAt = 1L,
            ),
        )
        srcModels.upsert(
            AiModelEntity(
                id = "orig-deepseek", name = "DeepSeek", provider = "DeepSeek",
                model = "deepseek-chat", baseUrl = "https://api.deepseek.com/v1",
                secretRef = "s2", apiKeyCount = 1, isActive = false, createdAt = 2L,
            ),
        )
        srcGroups.saveGroup(
            ModelGroup(
                id = "orig-group",
                name = "编程主力",
                description = "Claude 降级 DeepSeek",
                fallbackPolicy = ModelFallbackPolicy.ANY_ERROR,
                members = listOf(
                    ModelGroupMember("orig-claude", "claude-opus-4", sortOrder = 0),
                    ModelGroupMember("orig-deepseek", null, sortOrder = 1),
                ),
            ),
        )

        val srcCodec = AiProfileBackupCodec(
            srcModels, srcCreds, AiProfileWriter(srcModels, srcCreds, srcGroups), srcGroups,
        )
        val exportedJson = srcCodec.exportAll(includeApiKeys = true)

        val dstModels = MemoryModels()
        val dstGroups = MemoryGroups()
        val dstCreds = MemoryCredentialStore()
        val dstCodec = AiProfileBackupCodec(
            dstModels, dstCreds, AiProfileWriter(dstModels, dstCreds, dstGroups), dstGroups,
        )

        val importedCount = dstCodec.importProfiles(exportedJson, AiProfileImportMode.COPY).getOrThrow()
        assertEquals(2, importedCount)

        val importedGroups = dstGroups.listGroups()
        assertEquals(1, importedGroups.size)
        val restoredGroup = importedGroups.single()
        assertNotEquals("orig-group", restoredGroup.id)
        assertEquals("编程主力", restoredGroup.name)
        assertEquals(ModelFallbackPolicy.ANY_ERROR, restoredGroup.fallbackPolicy)
        assertEquals(2, restoredGroup.members.size)
        assertEquals("claude-opus-4", restoredGroup.members[0].modelVariant)
        assertNotEquals("orig-claude", restoredGroup.members[0].modelId)
        assertNotNull(dstModels.findById(restoredGroup.members[0].modelId))
        assertNotNull(dstModels.findById(restoredGroup.members[1].modelId))
    }

    @Test
    fun `BackupRecordPolicy upgradeLegacy backfills missing model group tables for pre-94 archives`() {
        val legacyTables = (BackupRecordPolicy.tables - setOf("model_groups", "model_group_members"))
            .associateWith { emptyList<JsonObject>() } +
            ("harness_sessions" to listOf(buildJsonObject { put("id", "s1"); put("title", "old") }))
        val upgraded = BackupRecordPolicy.upgradeLegacy(BackupRecords(legacyTables))
        assertTrue("model_groups" in upgraded.tables)
        assertTrue("model_group_members" in upgraded.tables)
        assertEquals(0, upgraded.tables.getValue("model_groups").size)
    }
}
