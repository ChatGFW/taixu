package top.wkbin.taixu.ui.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.harness.session.InteractiveSessionControl
import top.wkbin.taixu.harness.session.SessionTitleGenerator

/** 自动标题生成：开关/提示词/模型档案均可配（生成器内部去重）。 */
internal fun CoroutineScope.launchAutoTitle(
    harnessLoop: InteractiveSessionControl,
    settingsDataStore: AgentPreferences,
    titleGenerator: SessionTitleGenerator,
) {
    launch {
        harnessLoop.running.collect { isRunning ->
            if (isRunning || !settingsDataStore.autoTitleEnabled.first()) return@collect
            titleGenerator.maybeGenerate(harnessLoop.currentSessionId.value, harnessLoop.messages.value,
                promptOverride = settingsDataStore.autoTitlePrompt.first(),
                modelIdOverride = settingsDataStore.autoTitleModelId.first().ifBlank { null })
        }
    }
}
