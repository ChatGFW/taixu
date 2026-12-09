package top.wkbin.taixu.di.harness

import android.content.Context
import org.koin.dsl.module
import top.wkbin.taixu.harness.audio.OpenAiAudioTranscriptionClient
import top.wkbin.taixu.harness.memory.HybridMemoryRanker
import top.wkbin.taixu.harness.memory.MemoryVectorIndex
import top.wkbin.taixu.harness.memory.OpenAiCompatibleEmbeddingProvider

/** 轻量混合语义记忆索引与排序 DI 注册（独立文件以保持主模块不超基线行数）。 */
val semanticMemoryModule = module {
    single {
        MemoryVectorIndex(
            filesDir = get<Context>().filesDir,
            json = get(),
        )
    }
    single {
        OpenAiCompatibleEmbeddingProvider(
            okHttpClient = get(),
            json = get(),
        )
    }
    single {
        OpenAiAudioTranscriptionClient(
            okHttpClient = get(),
            json = get(),
        )
    }
    single {
        HybridMemoryRanker(
            vectorIndex = get(),
            remoteProvider = get(),
            preferences = get(),
        )
    }
}
