package top.wkbin.taixu.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.AppearancePreferences
import top.wkbin.taixu.core.model.SlimModeConfig
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf

@Composable
internal fun SlimModeSettingsCard() {
    val preferences = previewOrNull { koinInject<AppearancePreferences>() }
    val slim by preferences?.slimMode?.collectAsStateWithLifecycle(initialValue = SlimModeConfig())
        ?: previewStateOf(SlimModeConfig())
    val scope = rememberCoroutineScope()

    PersonalizationSection("精简模式") {
        PreferenceSegments {
            row {
                PersonalizationToggle(
                    icon = RuntimeIconName.Bot,
                    title = "收起分身群聊入口",
                    subtitle = "仅隐藏抽屉与顶栏入口，保留已有分身与记录",
                    checked = slim.hideBots,
                    onCheckedChange = { scope.launch { preferences?.setSlimMode(slim.copy(hideBots = it)) } },
                )
            }
            row {
                PersonalizationToggle(
                    icon = RuntimeIconName.Workspace,
                    title = "收起工作区快捷入口",
                    subtitle = "仅隐藏导轨与工作台入口，文件与目录完好保留",
                    checked = slim.hideWorkspace,
                    onCheckedChange = { scope.launch { preferences?.setSlimMode(slim.copy(hideWorkspace = it)) } },
                )
            }
            row {
                PersonalizationToggle(
                    icon = RuntimeIconName.Globe,
                    title = "收起内置浏览器入口",
                    subtitle = "隐藏聊天顶栏浏览器按钮，随时可恢复",
                    checked = slim.hideBrowser,
                    onCheckedChange = { scope.launch { preferences?.setSlimMode(slim.copy(hideBrowser = it)) } },
                )
            }
            row {
                PersonalizationToggle(
                    icon = RuntimeIconName.VisibilityOff,
                    title = "隐藏聊天内小玄猫",
                    subtitle = "收起欢迎页与输入框上的小猫（不影响桌面悬浮窗）",
                    checked = slim.hideXuanCat,
                    onCheckedChange = { scope.launch { preferences?.setSlimMode(slim.copy(hideXuanCat = it)) } },
                )
            }
            if (slim.anyHidden) {
                row {
                    SettingsRow(
                        icon = RuntimeIconName.Refresh,
                        title = "恢复全部入口",
                        subtitle = "当前已收起 ${slim.hiddenCount} 项入口",
                        onClick = { scope.launch { preferences?.setSlimMode(SlimModeConfig()) } },
                    )
                }
            }
        }
    }
}
