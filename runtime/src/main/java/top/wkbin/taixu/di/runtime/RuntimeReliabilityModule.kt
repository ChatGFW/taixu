package top.wkbin.taixu.di.runtime

import org.koin.dsl.module
import top.wkbin.taixu.runtime.proot.ProotProcessReaper
import top.wkbin.taixu.runtime.recovery.RuntimeLkgSnapshotStore
import top.wkbin.taixu.runtime.recovery.RuntimeRecoveryCoordinator
import top.wkbin.taixu.runtime.rootfs.RootfsMirrorProbeService
import top.wkbin.taixu.runtime.rootfs.RootfsSnapshotArchive
import top.wkbin.taixu.runtime.terminal.TerminalTranscriptStore

/** 运行时自愈与生命周期可靠性组件：自 koin/rootfs 模块拆出以控制单文件行数。 */
val runtimeReliabilityModule = module {
    single { ProotProcessReaper(logger = get()) }
    single { RuntimeLkgSnapshotStore(pathManager = get()) }
    single {
        RuntimeRecoveryCoordinator(
            pathManager = get(),
            safeModeTracker = get(),
            lkgStore = get(),
            processReaper = get(),
            logger = get(),
        )
    }
    single { RootfsMirrorProbeService(http = get()) }
    single { TerminalTranscriptStore(pathManager = get()) }
    single {
        RootfsSnapshotArchive(
            pathManager = get(),
            tarStreamExtractor = get(),
            rootfsValidator = get(),
            recoveryCoordinator = get(),
            logger = get(),
        )
    }
}
