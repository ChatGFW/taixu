package top.wkbin.taixu.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * 故障转移模型组表：记录组名、降级触发策略与是否作为全局默认路由目标。
 */
@Entity(
    tableName = "model_groups",
    indices = [Index(value = ["name"])],
)
data class ModelGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val fallbackPolicy: String = "retryable",
    val isActive: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 模型组有序成员表：按 [sortOrder] 决定主备顺位，支持指定同一档案内的 [modelVariant] 子模型。
 */
@Entity(
    tableName = "model_group_members",
    primaryKeys = ["groupId", "sortOrder"],
    indices = [
        Index(value = ["groupId"]),
        Index(value = ["modelId"]),
    ],
)
data class ModelGroupMemberEntity(
    val groupId: String,
    val sortOrder: Int,
    val modelId: String,
    val modelVariant: String? = null,
    val enabled: Boolean = true,
)

@Dao
interface ModelGroupDao {
    @Query("SELECT * FROM model_groups ORDER BY isActive DESC, createdAt ASC")
    fun observeGroups(): Flow<List<ModelGroupEntity>>

    @Query("SELECT * FROM model_group_members ORDER BY groupId ASC, sortOrder ASC")
    fun observeAllMembers(): Flow<List<ModelGroupMemberEntity>>

    @Query("SELECT * FROM model_groups ORDER BY isActive DESC, createdAt ASC")
    suspend fun listGroups(): List<ModelGroupEntity>

    @Query("SELECT * FROM model_group_members ORDER BY groupId ASC, sortOrder ASC")
    suspend fun listAllMembers(): List<ModelGroupMemberEntity>

    @Query("SELECT * FROM model_groups WHERE id = :id LIMIT 1")
    suspend fun findGroupById(id: String): ModelGroupEntity?

    @Query("SELECT * FROM model_groups WHERE isActive = 1 LIMIT 1")
    suspend fun activeGroup(): ModelGroupEntity?

    @Query("SELECT * FROM model_group_members WHERE groupId = :groupId ORDER BY sortOrder ASC")
    suspend fun listMembers(groupId: String): List<ModelGroupMemberEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroup(group: ModelGroupEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMembers(members: List<ModelGroupMemberEntity>)

    @Query("DELETE FROM model_group_members WHERE groupId = :groupId")
    suspend fun deleteMembersByGroup(groupId: String)

    @Query("DELETE FROM model_group_members WHERE modelId = :modelId")
    suspend fun deleteMembersByModel(modelId: String)

    @Query("DELETE FROM model_groups WHERE id = :id")
    suspend fun deleteGroupRow(id: String)

    @Query("UPDATE model_groups SET isActive = 0")
    suspend fun clearActiveGroups()

    @Query("UPDATE model_groups SET isActive = 1 WHERE id = :id")
    suspend fun setActiveGroup(id: String)

    @Query("UPDATE harness_models SET isActive = 0")
    suspend fun clearActiveModels()

    @Transaction
    suspend fun saveGroupWithMembers(group: ModelGroupEntity, members: List<ModelGroupMemberEntity>) {
        if (group.isActive) {
            clearActiveModels()
            clearActiveGroups()
        }
        upsertGroup(group)
        deleteMembersByGroup(group.id)
        if (members.isNotEmpty()) {
            insertMembers(members.mapIndexed { index, item -> item.copy(groupId = group.id, sortOrder = index) })
        }
    }

    @Transaction
    suspend fun deleteGroup(id: String) {
        deleteMembersByGroup(id)
        deleteGroupRow(id)
    }

    @Transaction
    suspend fun activateGroup(id: String) {
        if (findGroupById(id) == null) return
        clearActiveModels()
        clearActiveGroups()
        setActiveGroup(id)
    }
}
