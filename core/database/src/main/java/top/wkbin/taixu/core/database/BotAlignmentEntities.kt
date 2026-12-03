package top.wkbin.taixu.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "group_todos",
    foreignKeys = [
        ForeignKey(
            entity = GroupChatEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["groupId", "createdAt"])],
)
data class GroupTodoEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val title: String,
    val done: Boolean = false,
    val assigneeBotId: String? = null,
    val createdByBotId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "bot_secrets",
    indices = [
        Index(value = ["scopeBotId"]),
        Index(value = ["requestedByBotId"]),
    ],
)
data class BotSecretEntity(
    @PrimaryKey val name: String,
    val purpose: String,
    val scopeBotId: String? = null,
    val requestedByBotId: String? = null,
    /** SecretManager 加密后的密文；空串表示已发起 request-secret 请求、等待用户填写。 */
    val ciphertext: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

@Dao
interface GroupTodoDao {
    @Query("SELECT * FROM group_todos WHERE groupId = :groupId ORDER BY done ASC, createdAt ASC")
    fun observeForGroup(groupId: String): Flow<List<GroupTodoEntity>>

    @Query("SELECT * FROM group_todos WHERE groupId = :groupId ORDER BY done ASC, createdAt ASC")
    suspend fun listForGroup(groupId: String): List<GroupTodoEntity>

    @Query("SELECT * FROM group_todos WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): GroupTodoEntity?

    @Query("SELECT COUNT(*) FROM group_todos WHERE groupId = :groupId")
    suspend fun countForGroup(groupId: String): Int

    @Upsert
    suspend fun upsert(todo: GroupTodoEntity)

    @Query("DELETE FROM group_todos WHERE id = :id AND groupId = :groupId")
    suspend fun deleteById(groupId: String, id: String): Int

    @Query("DELETE FROM group_todos WHERE groupId = :groupId AND done = 1")
    suspend fun clearCompleted(groupId: String): Int
}

@Dao
interface BotSecretDao {
    @Query("SELECT * FROM bot_secrets ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<BotSecretEntity>>

    @Query("SELECT * FROM bot_secrets WHERE ciphertext = '' ORDER BY createdAt ASC")
    fun observePendingRequests(): Flow<List<BotSecretEntity>>

    @Query("SELECT * FROM bot_secrets ORDER BY name ASC")
    suspend fun listAll(): List<BotSecretEntity>

    @Query("SELECT * FROM bot_secrets WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): BotSecretEntity?

    @Upsert
    suspend fun upsert(secret: BotSecretEntity)

    @Query("DELETE FROM bot_secrets WHERE name = :name")
    suspend fun deleteByName(name: String): Int

    @Query("DELETE FROM bot_secrets WHERE scopeBotId = :botId OR (ciphertext = '' AND requestedByBotId = :botId)")
    suspend fun deleteForBot(botId: String)
}
