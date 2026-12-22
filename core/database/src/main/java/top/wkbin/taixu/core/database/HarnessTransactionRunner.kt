package top.wkbin.taixu.core.database

import androidx.room.withTransaction

/** 分支会话跨表写入（session + lanes + entries）共用的 Room 事务边界。 */
class HarnessTransactionRunner(private val database: AppDatabase) {
    suspend fun <T> run(block: suspend () -> T): T = database.withTransaction { block() }
}
