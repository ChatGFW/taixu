package top.wkbin.taixu.di.harness

import org.koin.dsl.module
import top.wkbin.taixu.core.database.HarnessTransactionRunner
import top.wkbin.taixu.harness.session.ConversationBranchMigration
import top.wkbin.taixu.harness.session.ConversationBranchTreeService

/** 会话分支数据层服务装配（独立文件，避免增大旧 KoinModule 基线行数）。 */
val branchTreeModule = module {
    single { HarnessTransactionRunner(database = get()) }
    single { ConversationBranchTreeService(repository = get(), treeStore = get(), sessionDao = get()) }
    single { ConversationBranchMigration(sessionDao = get(), repository = get(), forker = get(), transactionRunner = get()) }
}
