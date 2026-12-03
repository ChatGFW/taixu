package top.wkbin.taixu.di.runtime

import org.koin.dsl.module
import top.wkbin.taixu.runtime.prefetch.SandboxBootPrefetcher

internal val prefetchRuntimeModule = module {
    single { SandboxBootPrefetcher(pathManager = get(), logger = get()) }
}
