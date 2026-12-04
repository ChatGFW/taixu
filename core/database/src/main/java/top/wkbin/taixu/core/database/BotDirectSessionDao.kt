package top.wkbin.taixu.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Bot 私聊多会话映射：一个 Bot 可拥有多个独立私聊 Harness 会话，[BotEntity.sessionId] 指向当前活跃会话。 */
@Entity(
    tableName = "bot_direct_sessions",
    primaryKeys = ["botId", "sessionId"],
    indices = [
        Index(value = ["sessionId"], unique = true),
        Index(value = ["botId", "createdAt"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = BotEntity::class,
            parentColumns = ["id"],
            childColumns = ["botId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class BotDirectSessionEntity(
    val botId: String,
    val sessionId: String,
    val createdAt: Long,
)

@Dao
interface BotDirectSessionDao {
    @Query("SELECT sessionId FROM bot_direct_sessions WHERE botId = :botId ORDER BY createdAt DESC")
    fun observeSessionIdsForBot(botId: String): Flow<List<String>>

    @Query("SELECT sessionId FROM bot_direct_sessions WHERE botId = :botId ORDER BY createdAt DESC")
    suspend fun listSessionIdsForBot(botId: String): List<String>

    @Query("SELECT botId FROM bot_direct_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun findBotIdBySession(sessionId: String): String?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: BotDirectSessionEntity)

    @Query("DELETE FROM bot_direct_sessions WHERE sessionId = :sessionId")
    suspend fun deleteBySessionId(sessionId: String)

    @Query("DELETE FROM bot_direct_sessions WHERE botId = :botId")
    suspend fun deleteForBot(botId: String)
}
