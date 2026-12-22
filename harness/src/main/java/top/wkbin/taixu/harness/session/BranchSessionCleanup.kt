package top.wkbin.taixu.harness.session

import top.wkbin.taixu.core.database.HarnessSessionRepository

/** 所有删除会话入口统一：把子分支会话挂到父会话，并清掉指向被删会话的追溯起点。 */
internal suspend fun reparentBranchChildrenOnDelete(sessionId: String, sessionDao: HarnessSessionRepository) {
    val target = sessionDao.findById(sessionId) ?: return
    val now = System.currentTimeMillis()
    sessionDao.listAll().filter { it.parentSessionId == sessionId }.forEach { child ->
        sessionDao.upsert(child.copy(parentSessionId = target.parentSessionId, branchOriginEntryId = null, updatedAt = now))
    }
}
