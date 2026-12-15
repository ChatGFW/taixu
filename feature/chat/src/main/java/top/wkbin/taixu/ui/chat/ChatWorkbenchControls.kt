package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.ChatTopToolbarAction
import top.wkbin.taixu.core.model.RunMode
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.events.HarnessEvent
import top.wkbin.taixu.harness.session.ConversationBranch
import top.wkbin.taixu.ui.components.*
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * 顶栏「更多」工作台控制抽屉：
 * 1. 顶部快捷入口栏（工作空间/环境/窗口，单卡等分横排）
 * 2. 「会话控制」（运行与模型状态 2×2 均衡网格，奇数末项自动铺满整行）
 * 3. 「会话内容」（记忆/大纲/导出/自动朗读开关，统一列表卡）
 */
@Composable
internal fun ChatWorkbenchSheetBody(
    pinned: Set<ChatTopToolbarAction>,
    speech: ChatSpeechToggle?,
    repositoryHighlight: Boolean,
    toolchainHighlight: Boolean,
    runMode: RunMode,
    branch: ConversationBranch?,
    events: List<HarnessEvent>,
    running: Boolean,
    onOpenRepository: (() -> Unit)?,
    onOpenBots: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenOutline: () -> Unit,
    onExportMarkdown: (() -> Unit)?,
    onOpenRunModes: () -> Unit,
    onOpenBranches: () -> Unit,
    onOpenRuntime: () -> Unit,
    onOpenToolchain: () -> Unit,
    onOpenReasoning: (() -> Unit)?,
    onFloatingChat: (() -> Unit)?,
    closeThen: (() -> Unit) -> () -> Unit,
    onDismiss: () -> Unit = {},
) {
    val slim = LocalSlimModeConfig.current
    val quickEntries = buildList {
        if (ChatTopToolbarAction.REPOSITORY !in pinned && onOpenRepository != null) {
            add(WorkbenchAction(RuntimeIconName.GitBranch, stringResource(R.string.chat_repository),
                onClick = closeThen(onOpenRepository), highlighted = repositoryHighlight))
        }
        if (ChatTopToolbarAction.TOOLCHAIN !in pinned) {
            add(WorkbenchAction(RuntimeIconName.Wrench, stringResource(R.string.chat_toolchain_entry),
                detail = if (toolchainHighlight) stringResource(R.string.chat_workbench_tools_attention) else null,
                onClick = closeThen(onOpenToolchain), highlighted = toolchainHighlight))
        }
        if (ChatTopToolbarAction.FLOATING_CHAT !in pinned && onFloatingChat != null) {
            add(WorkbenchAction(RuntimeIconName.OpenInNew, stringResource(R.string.chat_workbench_floating_window),
                onClick = closeThen(onFloatingChat)))
        }
        if (ChatTopToolbarAction.BOTS !in pinned && !slim.hideBots) {
            add(WorkbenchAction(MainDestination.Bots.icon, stringResource(MainDestination.Bots.labelRes),
                onClick = closeThen(onOpenBots)))
        }
        if (ChatTopToolbarAction.WORKSPACE !in pinned && !slim.hideWorkspace) {
            add(WorkbenchAction(MainDestination.Workspace.icon, stringResource(MainDestination.Workspace.labelRes),
                onClick = closeThen(onOpenWorkshop)))
        }
    }

    val rounds = events.count { it is HarnessEvent.ProviderRoundStarted }
    val runtimeControls = buildList {
        if (ChatTopToolbarAction.RUN_MODE !in pinned) {
            add(WorkbenchAction(runModeIcon(runMode), stringResource(R.string.chat_menu_run_mode),
                stringResource(if (runMode == RunMode.PLAN) R.string.chat_run_mode_plan else R.string.chat_run_mode_build),
                closeThen(onOpenRunModes)))
        }
        if (ChatTopToolbarAction.REASONING !in pinned && onOpenReasoning != null) {
            add(WorkbenchAction(RuntimeIconName.Sparkles, stringResource(R.string.chat_reasoning_effort),
                stringResource(R.string.chat_reasoning_action), closeThen(onOpenReasoning)))
        }
        if (ChatTopToolbarAction.BRANCHES !in pinned) {
            add(WorkbenchAction(RuntimeIconName.GitBranch, stringResource(R.string.chat_branches_title),
                branch?.name ?: stringResource(R.string.chat_main_line), closeThen(onOpenBranches)))
        }
        if (ChatTopToolbarAction.RUNTIME !in pinned) {
            add(WorkbenchAction(RuntimeIconName.Logs, stringResource(R.string.chat_runtime_overview),
                if (running) stringResource(R.string.chat_round_number, rounds)
                else stringResource(R.string.chat_menu_runtime_subtitle, events.size),
                closeThen(onOpenRuntime), highlighted = running))
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val nav = LocalWorkbenchNavigation.current
        if (nav != null || quickEntries.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                nav?.invoke(onDismiss)
                if (quickEntries.isNotEmpty()) {
                    WorkbenchQuickDock(quickEntries)
                }
            }
        }
        if (runtimeControls.isNotEmpty()) {
            Column {
                RuntimeSectionTitle(stringResource(R.string.chat_workbench_session))
                WorkbenchActionGrid(runtimeControls)
            }
        }
        SessionContentCard(
            pinned = pinned,
            speech = speech.takeUnless { ChatTopToolbarAction.SPEECH in pinned },
            onOpenMemory = onOpenMemory,
            onOpenOutline = onOpenOutline,
            onExportMarkdown = onExportMarkdown,
            closeThen = closeThen,
        )
    }
}

/** 顶部快捷入口栏：常规字号且 ≤4 项时单卡等分横排；超过 4 项或大字号改走对齐网格避免断行空洞。 */
@Composable
private fun WorkbenchQuickDock(actions: List<WorkbenchAction>) {
    if (LocalDensity.current.fontScale > 1.3f || actions.size > 4) {
        WorkbenchActionGrid(actions)
        return
    }
    RuntimeSheetCard(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            actions.forEach { action ->
                WorkbenchQuickDockItem(action, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun WorkbenchQuickDockItem(action: WorkbenchAction, modifier: Modifier = Modifier) {
    val colors = RuntimeTheme.colorScheme
    val accent = action.highlighted
    val iconContainer = if (accent) colors.tertiaryContainer else colors.surfaceContainerHigh
    val iconTint = if (accent) colors.onTertiaryContainer else colors.onSurface.copy(alpha = 0.85f)
    Column(
        modifier = modifier
            .squircleSurface(Color.Transparent, 12.dp)
            .clickable(role = Role.Button, onClick = action.onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(32.dp).squircleBackground(iconContainer, 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            RuntimeIcon(action.icon, Modifier.size(18.dp), iconTint)
            if (accent) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(5.dp)
                        .background(colors.primary, CircleShape),
                )
            }
        }
        Text(
            text = action.label,
            style = RuntimeTheme.typography.labelMedium,
            color = if (accent) colors.primary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SessionContentCard(
    pinned: Set<ChatTopToolbarAction>,
    speech: ChatSpeechToggle?,
    onOpenMemory: () -> Unit,
    onOpenOutline: () -> Unit,
    onExportMarkdown: (() -> Unit)?,
    closeThen: (() -> Unit) -> () -> Unit,
) {
    val rows = buildList<@Composable () -> Unit> {
        if (ChatTopToolbarAction.MEMORY !in pinned) {
            add { WorkbenchRow(RuntimeIconName.Brain, stringResource(R.string.chat_memory_sheet_title), closeThen(onOpenMemory)) }
        }
        if (ChatTopToolbarAction.OUTLINE !in pinned) {
            add { WorkbenchRow(RuntimeIconName.List, stringResource(R.string.chat_outline_title), closeThen(onOpenOutline)) }
        }
        if (ChatTopToolbarAction.EXPORT_MARKDOWN !in pinned && onExportMarkdown != null) {
            add { WorkbenchRow(RuntimeIconName.Save, stringResource(R.string.chat_export_markdown), closeThen(onExportMarkdown)) }
        }
        speech?.let { toggle ->
            add {
                RuntimeSwitchPreference(
                    title = stringResource(R.string.chat_workbench_speech_title),
                    checked = toggle.enabled,
                    onCheckedChange = { toggle.onToggle() },
                    startAction = {
                        val badgeBg = if (toggle.enabled) RuntimeTheme.colorScheme.secondaryContainer else RuntimeTheme.colorScheme.surfaceContainerHigh
                        val badgeTint = if (toggle.enabled) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant
                        Box(
                            Modifier.padding(end = 10.dp).size(32.dp).squircleBackground(badgeBg, 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            RuntimeIcon(
                                if (toggle.enabled) RuntimeIconName.VolumeOn else RuntimeIconName.VolumeOff,
                                Modifier.size(18.dp),
                                badgeTint,
                            )
                        }
                    },
                    insideMargin = WorkbenchRowMargin,
                )
            }
        }
    }
    if (rows.isEmpty()) return
    Column {
        RuntimeSectionTitle(stringResource(R.string.chat_workbench_session_content))
        RuntimeSheetCard {
            rows.forEachIndexed { index, row ->
                if (index > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = 54.dp, end = 12.dp),
                        color = RuntimeTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
                row()
            }
        }
    }
}

@Composable
internal fun ChatWorkspaceBar(
    onOpenBrowser: (() -> Unit)?, browserHighlight: Boolean,
    onOpenRepository: (() -> Unit)?, repositoryHighlight: Boolean,
) {
    val entries = buildList {
        if (onOpenBrowser != null) add(WorkbenchAction(RuntimeIconName.Globe,
            stringResource(R.string.chat_browser_entry), onClick = onOpenBrowser, highlighted = browserHighlight))
        if (onOpenRepository != null) add(WorkbenchAction(RuntimeIconName.GitBranch,
            stringResource(R.string.chat_repository), onClick = onOpenRepository, highlighted = repositoryHighlight))
    }
    WorkbenchActionGrid(entries)
}

@Composable
internal fun ChatWorkbenchControls(
    runMode: RunMode, branch: ConversationBranch?, events: List<HarnessEvent>, running: Boolean,
    onRunMode: () -> Unit, onBranches: () -> Unit, onRuntime: () -> Unit, onTools: () -> Unit,
    toolchainHighlight: Boolean, onReasoning: (() -> Unit)? = null, onFloatingChat: (() -> Unit)? = null,
    speech: ChatSpeechToggle? = null,
    hideRunMode: Boolean = false,
    hideBranches: Boolean = false,
    hideRuntime: Boolean = false,
    hideToolchain: Boolean = false,
) {
    val rounds = events.count { it is HarnessEvent.ProviderRoundStarted }
    val actions = buildList {
        speech?.let { toggle -> add(WorkbenchAction(
            if (toggle.enabled) RuntimeIconName.VolumeOn else RuntimeIconName.VolumeOff,
            stringResource(if (toggle.enabled) R.string.chat_speech_disable else R.string.chat_speech_enable),
            onClick = toggle.onToggle, highlighted = toggle.enabled)) }
        if (!hideRunMode) {
            add(WorkbenchAction(runModeIcon(runMode), stringResource(R.string.chat_menu_run_mode),
                stringResource(if (runMode == RunMode.PLAN) R.string.chat_run_mode_plan else R.string.chat_run_mode_build), onRunMode))
        }
        if (!hideBranches) {
            add(WorkbenchAction(RuntimeIconName.GitBranch, stringResource(R.string.chat_branches_title),
                branch?.name ?: stringResource(R.string.chat_main_line), onBranches))
        }
        if (!hideRuntime) {
            add(WorkbenchAction(RuntimeIconName.Logs, stringResource(R.string.chat_runtime_overview),
                if (running) stringResource(R.string.chat_round_number, rounds)
                else stringResource(R.string.chat_menu_runtime_subtitle, events.size), onRuntime, highlighted = running))
        }
        if (!hideToolchain) {
            add(WorkbenchAction(RuntimeIconName.Wrench, stringResource(R.string.chat_toolchain_entry),
                if (toolchainHighlight) stringResource(R.string.chat_workbench_tools_attention) else null,
                onTools, highlighted = toolchainHighlight))
        }
        if (onReasoning != null) add(WorkbenchAction(RuntimeIconName.Sparkles,
            stringResource(R.string.chat_reasoning_effort), onClick = onReasoning))
        if (onFloatingChat != null) add(WorkbenchAction(RuntimeIconName.OpenInNew,
            stringResource(R.string.chat_workbench_floating_window), onClick = onFloatingChat))
    }
    WorkbenchActionGrid(actions)
}

private data class WorkbenchAction(
    val icon: RuntimeIconName,
    val label: String,
    val detail: String? = null,
    val onClick: () -> Unit,
    val highlighted: Boolean = false,
)

/** 字号很大时改单列；双列出现奇数末项时自动铺满整行，避免半行留白。 */
@Composable
private fun WorkbenchActionGrid(actions: List<WorkbenchAction>) {
    if (actions.isEmpty()) return
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { action ->
                    WorkbenchActionTile(action, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

/** 图标底块与标题/副标题横排，保持双列瓷砖视觉重心齐平。 */
@Composable
private fun WorkbenchActionTile(action: WorkbenchAction, modifier: Modifier = Modifier) {
    val colors = RuntimeTheme.colorScheme
    val accent = action.highlighted
    val contentColor = if (accent) colors.onTertiaryContainer else colors.onSurface
    val iconContainer = if (accent) colors.onTertiaryContainer.copy(alpha = 0.12f) else colors.surfaceContainerHigh
    RuntimeSheetCard(
        modifier = modifier,
        containerColor = if (accent) colors.tertiaryContainer else null,
        onClick = action.onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(32.dp).squircleBackground(iconContainer, 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                RuntimeIcon(
                    action.icon,
                    Modifier.size(18.dp),
                    if (accent) colors.onTertiaryContainer else colors.onSurface.copy(alpha = 0.85f),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(action.label, style = RuntimeTheme.typography.labelLarge, color = contentColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                action.detail?.let {
                    Text(it, style = RuntimeTheme.typography.bodySmall,
                        color = if (accent) colors.onTertiaryContainer else colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val WorkbenchRowMargin = PaddingValues(horizontal = 12.dp, vertical = 9.dp)

@Composable
private fun WorkbenchRow(icon: RuntimeIconName, title: String, onClick: () -> Unit) {
    RuntimeArrowPreference(
        title = title,
        startAction = {
            Box(
                Modifier.padding(end = 10.dp).size(32.dp)
                    .squircleBackground(RuntimeTheme.colorScheme.surfaceContainerHigh, 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                RuntimeIcon(icon, Modifier.size(18.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
            }
        },
        onClick = onClick,
        insideMargin = WorkbenchRowMargin,
    )
}
