package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import top.wkbin.taixu.ui.components.RuntimeLinearProgressIndicator as LinearProgressIndicator
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.RuntimeExpandChevron
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.theme.chatBackdropSurface
import top.wkbin.taixu.ui.theme.chatSoftDropShadow

/**
 * 会话级结构化任务规划看板：数据来自模型通过 plan 工具写入的 AgentPlanEntity，
 * 与叙述文本中 `- [ ]` 正则卡片互补——模型不输出 markdown 时进度依然可见、可核验。
 */
@Composable
internal fun SessionPlanBoardCard(
    goal: String,
    steps: List<PlanStepUi>,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(true) }
    val completedCount = steps.count { it.isCompleted }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerLow, 14.dp)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                expanded = !expanded
            }
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .animateContentSize(RuntimeTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeIcon(RuntimeIconName.List, Modifier.size(16.dp), RuntimeTheme.colorScheme.primary)
            Text(
                goal.ifBlank { stringResource(R.string.chat_plan_board_header) },
                style = RuntimeTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.chat_plan_board_progress, completedCount, steps.size),
                style = RuntimeTheme.typography.labelMedium,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            RuntimeExpandChevron(
                expanded = expanded,
                modifier = Modifier.size(14.dp),
                tint = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = { PlanStepParser.progress(steps) },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            trackColor = RuntimeTheme.colorScheme.surfaceContainerHighest,
        )
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeIn(),
            exit = shrinkVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                steps.forEach { step ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (step.isCompleted) {
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .background(RuntimeTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                RuntimeIcon(
                                    RuntimeIconName.Check,
                                    Modifier.size(9.dp),
                                    tint = RuntimeTheme.colorScheme.onPrimary,
                                )
                            }
                        } else {
                            val ringColor = if (step.isInProgress) RuntimeTheme.colorScheme.primary
                            else RuntimeTheme.colorScheme.outline.copy(alpha = 0.55f)
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .border(1.3.dp, ringColor, CircleShape),
                            )
                        }
                        Text(
                            step.title,
                            style = RuntimeTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (step.isCompleted) TextDecoration.LineThrough else null,
                            color = if (step.isCompleted) RuntimeTheme.colorScheme.onSurfaceVariant else RuntimeTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 常驻置底计划条：固定在消息列表与输入框之间，消息滚动时始终可见。
 *
 * 折叠态：单行显示「当前步骤（首个未完成项）」+ 进度计数 + 细进度条。
 * 展开态：inline 展示完整步骤列表（与 [SessionPlanBoardCard] 同款步骤渲染）。
 * 全部完成时显示「✓ 所有步骤已完成」。
 */
@Composable
internal fun StickyPlanBar(
    goal: String,
    steps: List<PlanStepUi>,
    modifier: Modifier = Modifier,
    running: Boolean = false,
    onIntervene: ((String) -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    if (steps.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    var expanded by remember { mutableStateOf(false) }
    var interventionStepIndex by remember { mutableStateOf<Int?>(null) }
    val completedCount = steps.count { it.isCompleted }
    val allDone = completedCount == steps.size
    val activeStep = steps.firstOrNull { !it.isCompleted && it.isInProgress } ?: steps.firstOrNull { !it.isCompleted }

    val planShape = RuntimeTheme.shapes.medium
    Column(
        modifier = modifier
            .fillMaxWidth()
            .chatSoftDropShadow(planShape)
            .squircleSurface(chatBackdropSurface(RuntimeTheme.colorScheme.surfaceContainer), 14.dp)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                expanded = !expanded
            }
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .animateContentSize(RuntimeTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        // ── 标题行 ──
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeIcon(
                if (allDone) RuntimeIconName.Check else RuntimeIconName.Checklist,
                Modifier.size(15.dp),
                if (allDone) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = when {
                    allDone -> stringResource(R.string.chat_plan_bar_all_done)
                    activeStep != null -> activeStep.title
                    else -> goal.ifBlank { stringResource(R.string.chat_plan_board_header) }
                },
                style = RuntimeTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
                color = if (allDone) RuntimeTheme.colorScheme.onSurfaceVariant else RuntimeTheme.colorScheme.onSurface,
            )
            // 进度计数 chip
            Box(
                modifier = Modifier
                    .squircleBackground(RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f), 6.dp)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    stringResource(R.string.chat_plan_board_progress, completedCount, steps.size),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.primary,
                )
            }
            RuntimeExpandChevron(
                expanded = expanded,
                modifier = Modifier.size(14.dp),
                tint = RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
            if (onDismiss != null && (allDone || !running)) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    RuntimeIcon(
                        RuntimeIconName.Close,
                        modifier = Modifier.size(13.dp),
                        tint = RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
        }
        // 细进度条（始终显示）
        LinearProgressIndicator(
            progress = { PlanStepParser.progress(steps) },
            modifier = Modifier.fillMaxWidth().height(2.5.dp).clip(CircleShape),
            color = RuntimeTheme.colorScheme.primary,
            trackColor = RuntimeTheme.colorScheme.surfaceContainerHighest,
        )
        // 展开：完整步骤列表（带最大高度保护与垂直滚动）
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeIn(),
            exit = shrinkVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEachIndexed { stepIdx, step ->
                    val isActive = step == activeStep && !allDone
                    val stepMod = if (onIntervene != null) Modifier.clickable { interventionStepIndex = stepIdx } else Modifier
                    Row(
                        modifier = stepMod.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (step.isCompleted) {
                            Box(Modifier.size(14.dp).background(RuntimeTheme.colorScheme.primary, CircleShape), Alignment.Center) {
                                RuntimeIcon(RuntimeIconName.Check, Modifier.size(8.dp), RuntimeTheme.colorScheme.onPrimary)
                            }
                        } else {
                            val ringColor = if (isActive) RuntimeTheme.colorScheme.primary
                            else RuntimeTheme.colorScheme.outline.copy(alpha = 0.55f)
                            Box(Modifier.size(14.dp).border(1.3.dp, ringColor, CircleShape))
                        }
                        Text(
                            step.title,
                            style = RuntimeTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textDecoration = if (step.isCompleted) TextDecoration.LineThrough else null,
                            color = when {
                                step.isCompleted -> RuntimeTheme.colorScheme.onSurfaceVariant
                                isActive -> RuntimeTheme.colorScheme.onSurface
                                else -> RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                            },
                            fontWeight = if (isActive) FontWeight.Medium else null,
                        )
                    }
                }
            }
        }
    }
    if (onIntervene != null && interventionStepIndex != null) {
        PlanTimelineInterventionSheet(
            goal = goal, steps = steps, initialSelectedIndex = interventionStepIndex,
            onIntervene = onIntervene, onDismiss = { interventionStepIndex = null },
        )
    }
}
