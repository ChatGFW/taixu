package top.wkbin.taixu.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.feature.workspace.R
import top.wkbin.taixu.runtime.ProjectType
import top.wkbin.taixu.runtime.WorkspaceProject
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton as FilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeLinearProgressIndicator as LinearProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeTextButton as TextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

/** 工坊项目卡片：类型徽章 + 路径/体积 + 快捷操作栏。 */
@Composable
internal fun ProjectCard(
    project: WorkspaceProject,
    busy: Boolean,
    isBuilding: Boolean,
    onOpenExplorer: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenWorkflows: () -> Unit,
    onRunProject: () -> Unit,
    onShowBuildLog: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    // 颜色收敛：项目类型标识改用主题色轮替，不再引入主题外硬编码色
    val typeBadgeColor = when (project.projectType) {
        ProjectType.ANDROID -> RuntimeTheme.colorScheme.primary
        ProjectType.FLUTTER -> RuntimeTheme.colorScheme.secondary
        ProjectType.REVERSE -> RuntimeTheme.colorScheme.tertiary
        ProjectType.GENERAL, ProjectType.TAIXU_PLUGIN -> RuntimeTheme.colorScheme.primary
    }

    val typeIcon = when (project.projectType) {
        ProjectType.ANDROID -> RuntimeIconName.Android
        ProjectType.FLUTTER -> RuntimeIconName.Flutter
        ProjectType.REVERSE -> RuntimeIconName.Reverse
        ProjectType.GENERAL, ProjectType.TAIXU_PLUGIN -> RuntimeIconName.Code
    }

    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RuntimeTheme.shapes.extraLarge,
        containerColor = RuntimeTheme.colorScheme.surfaceContainer,
        contentPadding = PaddingValues(16.dp),
        // 减法：常态无边框，仅构建中保留主色描边作为状态提示
        borderColor = if (isBuilding) RuntimeTheme.colorScheme.primary else Color.Transparent,
        onClick = onOpenExplorer,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconTile(typeIcon, size = 40.dp, color = typeBadgeColor)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = project.name,
                            style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = if (isBuilding) stringResource(R.string.workspace_building_badge) else project.projectType.displayName,
                            style = RuntimeTheme.typography.labelSmall,
                            color = if (isBuilding) RuntimeTheme.colorScheme.primary else typeBadgeColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .squircleBackground(
                                    if (isBuilding) RuntimeTheme.colorScheme.primaryContainer else typeBadgeColor.copy(alpha = 0.12f),
                                    6.dp,
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = "${project.linuxPath} · ${project.sizeBytes.toReadableSize()}",
                        style = RuntimeTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                        ),
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                RuntimeIconMenu(
                    entries = listOf(
                        DropdownEntry(
                            items = listOf(
                                DropdownItem(
                                    text = stringResource(R.string.workspace_open_terminal),
                                    icon = { mod -> RuntimeIcon(RuntimeIconName.Terminal, mod.size(17.dp)) },
                                    onClick = onOpenTerminal,
                                ),
                                DropdownItem(
                                    text = "运行工作流",
                                    icon = { mod -> RuntimeIcon(RuntimeIconName.Hub, mod.size(17.dp)) },
                                    onClick = onOpenWorkflows,
                                ),
                                DropdownItem(
                                    text = stringResource(R.string.workspace_export_project),
                                    icon = { mod -> RuntimeIcon(RuntimeIconName.Compress, mod.size(17.dp)) },
                                    onClick = onExport,
                                ),
                                DropdownItem(
                                    text = stringResource(R.string.workspace_delete_project),
                                    icon = { mod -> RuntimeIcon(RuntimeIconName.Trash, mod.size(17.dp), RuntimeTheme.colorScheme.error) },
                                    onClick = onDelete,
                                ),
                            ),
                        ),
                    ),
                    enabled = !busy,
                    modifier = Modifier.size(36.dp),
                ) {
                    RuntimeIcon(
                        RuntimeIconName.More,
                        Modifier.size(18.dp),
                        RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isBuilding) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                    color = RuntimeTheme.colorScheme.primary,
                )
            }

            // 快捷操作栏：靠右紧凑胶囊排布，不再单按钮撑满全卡
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onOpenAgent,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RuntimeIcon(RuntimeIconName.Sparkles, Modifier.size(14.dp), RuntimeTheme.colorScheme.primary)
                        Text("AI 协作", style = RuntimeTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                    }
                }
                if (project.projectType == ProjectType.ANDROID ||
                    project.projectType == ProjectType.FLUTTER || project.projectType == ProjectType.TAIXU_PLUGIN
                ) {
                    FilledTonalButton(
                        onClick = if (isBuilding) onShowBuildLog else onRunProject,
                        enabled = !busy || isBuilding,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (isBuilding) {
                                RuntimeCircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(stringResource(R.string.workspace_compiling), style = RuntimeTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                            } else {
                                RuntimeIcon(RuntimeIconName.Play, Modifier.size(14.dp), tint = typeBadgeColor)
                                Text(
                                    stringResource(
                                        if (project.projectType == ProjectType.TAIXU_PLUGIN) R.string.workspace_plugin_debug_import
                                        else R.string.workspace_run_on_device,
                                    ),
                                    style = RuntimeTheme.typography.labelMedium,
                                    color = typeBadgeColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                } else {
                    FilledTonalButton(
                        onClick = onOpenTerminal,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            RuntimeIcon(RuntimeIconName.Terminal, Modifier.size(14.dp), RuntimeTheme.colorScheme.onSurface)
                            Text(stringResource(R.string.workspace_terminal), style = RuntimeTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

private fun Long.toReadableSize(): String = when {
    this < 1024 -> "$this B"
    this < 1024 * 1024 -> "%.1f KB".format(this / 1024.0)
    this < 1024 * 1024 * 1024 -> "%.1f MB".format(this / (1024.0 * 1024))
    else -> "%.1f GB".format(this / (1024.0 * 1024 * 1024))
}
