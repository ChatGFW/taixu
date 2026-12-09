package top.wkbin.taixu.di.runtime

import org.koin.dsl.module
import top.wkbin.taixu.runtime.audio.VoiceCaptureController

/** 轻量端侧语音采集与 VAD DI 注册（独立文件以遵守单文件行数上限）。 */
val runtimeAudioModule = module {
    single { VoiceCaptureController(context = get()) }
}
