package top.wkbin.taixu.harness.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.harness.checkpoint.SessionForkConversationRewinder

/** 旧分支批量迁移结果。 */
data class BranchMigrationResult(val migrated: Int, val failed: Int)

/** 把旧版本的单会话 `branch:*` lane 幂等迁移为独立分支会话。 */
class ConversationBranchMigration(
    private val sessionDao: HarnessSessionRepository,
    private val repository: HarnessRuntimeRepository,
    private val forker: SessionForkConversationRewinder,
    private val transactionRunner: top.wkbin.taixu.core.database.HarnessTransactionRunner? = null,
) {
    suspend fun migrateAll(): Int = migrateAllWithResult().migrated

    suspend fun migrateAllWithResult(): BranchMigrationResult {
        val snapshot = sessionDao.listAll()
        var migrated = 0
        var failed = 0
        for (session in snapshot) {
            try {
                migrated += migrateSession(session.id)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                failed++
            }
        }
        return BranchMigrationResult(migrated = migrated, failed = failed)
    }

    suspend fun migrateSession(sessionId: String): Int {
        sessionDao.findById(sessionId) ?: return 0
        val lanes = repository.observeLanes(sessionId).first()
        val branches = lanes.filter { it.name.startsWith(ConversationBranchTreeService.BRANCH_PREFIX) }
        if (branches.isEmpty()) return 0
        val allSessions = sessionDao.listAll()
        val byId = allSessions.associateBy { it.id }
        fun belongs(candidate: HarnessSessionEntity): Boolean {
            var cursor = candidate.parentSessionId
            val seen = HashSet<String>()
            var guard = 0
            while (cursor != null && guard++ <= allSessions.size && seen.add(cursor)) {
                if (cursor == sessionId) return true
                cursor = byId[cursor]?.parentSessionId
            }
            return false
        }
        val existing = allSessions
            .filter { it.branchSourceLane != null && belongs(it) }
            .associateBy { it.branchSourceLane!! }
        var created = 0
        val work: suspend () -> Unit = {
            branches.forEach { lane ->
                if (existing[lane.name] != null) return@forEach
                val newId = forker.forkBranchSession(
                    sourceSessionId = sessionId,
                    atEntryId = lane.leafId,
                    titleOverride = ConversationBranchTreeService.laneDisplayName(lane),
                    parentSessionId = sessionId,
                    originEntryId = lane.leafId,
                    sourceLane = lane.name,
                    allowEmpty = true,
                )
                if (newId != null) created++
            }
            branches.forEach { lane -> repository.deleteLane(sessionId, lane.name) }
        }
        if (transactionRunner != null) transactionRunner.run { work() } else work()
        return created
    }
}
