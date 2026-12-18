package top.wkbin.taixu.di.harness

import org.koin.dsl.module
import top.wkbin.taixu.harness.session.MessageVariantService

/** 消息候选切换服务独立注册，避免撑大 harness 主 Koin 模块的架构棘轮。 */
val messageVariantModule = module {
    single { MessageVariantService(repository = get(), treeStore = get()) }
}
