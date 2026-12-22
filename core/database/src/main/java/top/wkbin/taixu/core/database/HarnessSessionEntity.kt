package top.wkbin.taixu.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Index
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.model.RunMode

/** Harness 会话：一条会话聚合一批消息，并记录使用的模型。 */
@Entity(tableName = "harness_sessions", indices = [Index(value = ["updatedAt"])])
data class HarnessSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** Bound model profile id. Null keeps legacy fallback to the global default profile. */
    val modelId: String?,
    /** Concrete provider model id selected inside [modelId]'s profile. */
    val modelVariant: String? = null,
    val workspace: String = "",
    /** Explicit type selected for empty/imported workspaces; blank means auto-detect. */
    val projectType: String = "",
    /** Tool approval authority for this session; new sessions inherit the global default. */
    val approvalMode: String = ApprovalMode.FULL_ACCESS.id,
    /** 运行意图（BUILD/PLAN），与 [approvalMode] 正交；新会话继承全局默认。 */
    @ColumnInfo(defaultValue = "build") val runMode: String = RunMode.BUILD.id,
    /** Pre-SSH history binds to the local distro on first use; portable imports require a new session. */
    @ColumnInfo(defaultValue = "'unbound'") val executionTargetJson: String? = null,
    /** 置顶时间戳（0 = 未置顶）；会话抽屉置顶分区排序键 */
    @ColumnInfo(defaultValue = "0") val pinnedAt: Long = 0,
    /** 独立分支会话的父会话 id；null = 根会话。 */
    val parentSessionId: String? = null,
    /** 分支克隆来源的消息 entry id（用于展示/追溯）。 */
    val branchOriginEntryId: String? = null,
    /** 旧会话内分支迁移来源 lane 名；用于幂等迁移与去重。 */
    val branchSourceLane: String? = null,
)

@Dao
interface HarnessSessionDao {
    @Query("UPDATE harness_sessions SET executionTargetJson = :target WHERE id = :id AND (executionTargetJson IS NULL OR executionTargetJson = 'unbound')")
    suspend fun bindExecutionTargetIfAbsent(id: String, target: String)

    @androidx.room.Transaction
    suspend fun bindExecutionTarget(id: String, target: String): String? {
        bindExecutionTargetIfAbsent(id, target)
        return findById(id)?.executionTargetJson
    }

    @Query("SELECT * FROM harness_sessions ORDER BY pinnedAt != 0 DESC, pinnedAt DESC, updatedAt DESC")
    fun observeAll(): Flow<List<HarnessSessionEntity>>

    /** 置顶/取消置顶（pinnedAt=0 取消；updatedAt 不动，避免置顶动作扰动最近排序） */
    @Query("UPDATE harness_sessions SET pinnedAt = :pinnedAt WHERE id = :id")
    suspend fun setPinned(id: String, pinnedAt: Long)

    @Query("SELECT * FROM harness_sessions WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): HarnessSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: HarnessSessionEntity)

    @androidx.room.Transaction
    suspend fun upsert(session: HarnessSessionEntity) {
        val bound = findById(session.id)?.executionTargetJson
        insert(if (bound == null) session else session.copy(executionTargetJson = bound))
    }

    @Query("UPDATE harness_sessions SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: String, updatedAt: Long)

    @Query("UPDATE harness_sessions SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun rename(id: String, title: String, updatedAt: Long)

    /** 会话分支切换：持久化活动分支名与主线寄存叶（不动 updatedAt，避免切换分支扰动会话排序）。 */
    @Query("UPDATE harness_sessions SET approvalMode = :approvalMode, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setApprovalMode(id: String, approvalMode: String, updatedAt: Long)

    @Query("UPDATE harness_sessions SET approvalMode = :approvalMode, updatedAt = :updatedAt")
    suspend fun setApprovalModeForAll(approvalMode: String, updatedAt: Long)

    @Query("UPDATE harness_sessions SET runMode = :runMode, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setRunMode(id: String, runMode: String, updatedAt: Long)

    @Query("UPDATE harness_sessions SET modelId = :modelId, modelVariant = :modelVariant, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setModelSelection(id: String, modelId: String?, modelVariant: String?, updatedAt: Long)

    @Query("DELETE FROM harness_sessions WHERE id = :id")
    suspend fun deleteSessionRow(id: String)

    @Query("DELETE FROM bot_group_sessions WHERE sessionId = :id")
    suspend fun deleteBotGroupSession(id: String)

    @Query("DELETE FROM bot_assignments WHERE sessionId = :id")
    suspend fun deleteBotAssignments(id: String)

    @androidx.room.Transaction
    suspend fun deleteSession(id: String) {
        deleteBotAssignments(id)
        deleteBotGroupSession(id)
        deleteSessionRow(id)
    }

    @Query("SELECT COUNT(*) FROM harness_sessions WHERE (:start IS NULL OR createdAt >= :start) AND (:end IS NULL OR createdAt < :end)")
    suspend fun countInRange(start: Long?, end: Long?): Int

    @Query("SELECT * FROM harness_sessions")
    suspend fun listAll(): List<HarnessSessionEntity>
}
