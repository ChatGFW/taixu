package top.wkbin.taixu.ui.settings

import androidx.compose.runtime.setValue

import androidx.compose.runtime.getValue

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.datastore.RemoteServerRepository
import top.wkbin.taixu.ui.components.*
import top.wkbin.taixu.feature.settings.R
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollViewport

/** Gate before constructing local ViewModels, including navigation/search/deep-link entry points. */
@Composable
internal fun LocalSettingsGate(title: String, onBack: () -> Unit, unavailableContent: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val repository = koinInject<RemoteServerRepository>()
    val active by repository.activeId.collectAsStateWithLifecycle()
    if (active == null) content()
    else Scaffold(
        containerColor = RuntimeTheme.colorScheme.surface,
        topBar = { RuntimeTopBar(title = title, onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(runtimeScrollViewport(padding))
                .verticalScroll(rememberScrollState())
                .padding(
                    runtimeScrollContentPadding(
                        padding,
                        runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
                    ),
                ),
            verticalArrangement = Arrangement.spacedBy(RuntimeSpacing.cardGap),
        ) {
            NoticeBanner(text = "此功能管理手机上的 Linux、插件和配置，当前主系统无法使用。请先在「Linux 系统管理」中切回本地系统。")
            Text("服务器工具链可通过智枢命令管理；手机目录不会自动挂载或同步到服务器。", style = RuntimeTheme.typography.bodyMedium)
            unavailableContent()
            RuntimeTextButton(onClick = onBack) { Text("返回") }
        }
    }
}

@Composable
fun LocalLlmScreen(onBack: () -> Unit, onOpenEngine: () -> Unit, viewModel: LocalLlmViewModel? = null) =
    LocalSettingsGate("本地 LLM", onBack) { LocalLlmContent(onBack, onOpenEngine, viewModel ?: koinViewModel()) }

@Composable
fun ToolDetailScreen(toolId: String, onBack: () -> Unit, onLaunchTerminal: (String) -> Unit,
    onStartAiHealing: (String, String, List<String>) -> Unit = { _, _, _ -> },
    onOpenPluginPage: (String) -> Unit = {}, viewModel: ToolDetailViewModel? = null) =
    LocalSettingsGate("本机插件", onBack) { LocalToolDetailContent(toolId, onBack, onLaunchTerminal, onStartAiHealing, onOpenPluginPage, viewModel ?: koinViewModel()) }

@Composable
fun ToolCenterScreen(onBack: () -> Unit, onLaunchPty: (String) -> Unit, onOpenToolDetail: (String) -> Unit = {},
    onStartAiHealing: (String, String, List<String>) -> Unit = { _, _, _ -> }, viewModel: ToolCenterViewModel? = null,
    onOpenLibrary: () -> Unit = {}, onOpenBuiltinFeatures: () -> Unit = {}, onOpenWebPlugins: () -> Unit = {}) =
    LocalSettingsGate("插件中心", onBack, unavailableContent = {
        RuntimeTextButton(onClick = onOpenBuiltinFeatures) { Text(androidx.compose.ui.res.stringResource(R.string.plugin_center_builtin)) }
    }) { LocalToolCenterContent(onBack, onLaunchPty, onOpenToolDetail, onStartAiHealing, viewModel ?: koinViewModel(), onOpenLibrary, onOpenBuiltinFeatures, onOpenWebPlugins) }
