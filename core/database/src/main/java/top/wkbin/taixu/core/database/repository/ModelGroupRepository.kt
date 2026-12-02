package top.wkbin.taixu.core.database.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import top.wkbin.taixu.core.database.ModelGroupDao
import top.wkbin.taixu.core.database.ModelGroupEntity
import top.wkbin.taixu.core.database.ModelGroupMemberEntity
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupMember

/**
 * 故障转移模型组持久化仓储边界（业务模块仅依赖本接口，严禁直连 Room DAO）。
 */
interface ModelGroupRepository {
    fun observeGroups(): Flow<List<ModelGroup>>
    suspend fun listGroups(): List<ModelGroup>
    suspend fun findGroup(id: String): ModelGroup?
    suspend fun activeGroup(): ModelGroup?
    suspend fun saveGroup(group: ModelGroup)
    suspend fun deleteGroup(id: String)
    suspend fun activateGroup(id: String)
    suspend fun clearActiveGroup()
    suspend fun removeMemberReferences(modelId: String)
}

class RoomModelGroupRepository(
    private val dao: ModelGroupDao,
) : ModelGroupRepository {

    override fun observeGroups(): Flow<List<ModelGroup>> =
        combine(dao.observeGroups(), dao.observeAllMembers()) { groups, members ->
            val byGroup = members.groupBy { it.groupId }
            groups.map { it.toDomain(byGroup[it.id].orEmpty()) }
        }

    override suspend fun listGroups(): List<ModelGroup> {
        val groups = dao.listGroups()
        if (groups.isEmpty()) return emptyList()
        val byGroup = dao.listAllMembers().groupBy { it.groupId }
        return groups.map { it.toDomain(byGroup[it.id].orEmpty()) }
    }

    override suspend fun findGroup(id: String): ModelGroup? {
        val entity = dao.findGroupById(id) ?: return null
        return entity.toDomain(dao.listMembers(entity.id))
    }

    override suspend fun activeGroup(): ModelGroup? {
        val entity = dao.activeGroup() ?: return null
        return entity.toDomain(dao.listMembers(entity.id))
    }

    override suspend fun saveGroup(group: ModelGroup) {
        val now = System.currentTimeMillis()
        val entity = ModelGroupEntity(
            id = group.id,
            name = group.name.trim(),
            description = group.description.trim(),
            fallbackPolicy = group.fallbackPolicy.id,
            isActive = group.isActive,
            createdAt = group.createdAt.takeIf { it > 0L } ?: now,
            updatedAt = group.updatedAt.takeIf { it > 0L } ?: now,
        )
        val members = group.members.mapIndexed { index, member ->
            ModelGroupMemberEntity(
                groupId = group.id,
                sortOrder = index,
                modelId = member.modelId.trim(),
                modelVariant = member.modelVariant?.trim()?.takeIf { it.isNotEmpty() },
                enabled = member.enabled,
            )
        }
        dao.saveGroupWithMembers(entity, members)
    }

    override suspend fun deleteGroup(id: String) = dao.deleteGroup(id)

    override suspend fun activateGroup(id: String) = dao.activateGroup(id)

    override suspend fun clearActiveGroup() = dao.clearActiveGroups()

    override suspend fun removeMemberReferences(modelId: String) = dao.deleteMembersByModel(modelId)
}

private fun ModelGroupEntity.toDomain(members: List<ModelGroupMemberEntity>): ModelGroup =
    ModelGroup(
        id = id,
        name = name,
        description = description,
        fallbackPolicy = ModelFallbackPolicy.fromId(fallbackPolicy),
        isActive = isActive,
        members = members.sortedBy { it.sortOrder }.map { member ->
            ModelGroupMember(
                modelId = member.modelId,
                modelVariant = member.modelVariant?.takeIf { it.isNotBlank() },
                sortOrder = member.sortOrder,
                enabled = member.enabled,
            )
        },
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
