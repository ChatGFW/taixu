package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.*
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.settings.R
import top.wkbin.taixu.ui.components.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginCenterActions(
    onDownload: () -> Unit, onImport: () -> Unit, onBuiltinFeatures: () -> Unit, onWebPlugins: () -> Unit,
    enabled: Boolean = true,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.plugin_center_intro),
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                RuntimeActionRow {
                    RuntimeButton(onClick = onDownload, enabled = enabled) {
                        RuntimeIcon(RuntimeIconName.Download, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.plugin_center_download), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    RuntimeFilledTonalButton(onClick = onImport, enabled = enabled) {
                        RuntimeIcon(RuntimeIconName.FolderOpen, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.plugin_center_import), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth()) {
            PreferenceSurface(first = true, last = false) {
                SettingsRow(
                    icon = RuntimeIconName.Extension,
                    title = stringResource(R.string.plugin_center_builtin),
                    subtitle = "管理内置可选能力模块开关",
                    onClick = onBuiltinFeatures,
                    tonalIcon = true,
                )
            }
            PreferenceSurface(first = false, last = true) {
                SettingsRow(
                    icon = RuntimeIconName.Globe,
                    title = stringResource(R.string.plugin_center_web),
                    subtitle = "管理已安装的交互式 Web 扩展页面",
                    onClick = { if (enabled) onWebPlugins() },
                    tonalIcon = true,
                )
            }
        }
    }
}
