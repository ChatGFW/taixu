package top.wkbin.taixu.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import top.wkbin.taixu.core.model.SlimModeConfig

/** 当前界面生效的精简模式状态（默认全显示，仅隐藏入口、不删任何数据）。 */
val LocalSlimModeConfig = compositionLocalOf { SlimModeConfig() }

@Composable
fun ProvideSlimModeConfig(
    config: SlimModeConfig,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalSlimModeConfig provides config, content = content)
}
