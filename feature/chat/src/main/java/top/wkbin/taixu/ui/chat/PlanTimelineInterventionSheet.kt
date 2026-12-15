package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.TaiXuHaptics
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

internal object PlanInterventionFormatter {
    fun pauseAtStep(step: PlanStepUi): String =
        "[过程干预] 请在完成当前安全动作后暂停并停在步骤 #${step.index}「${step.title}」，等我确认后再继续。"

    fun prioritizeStep(step: PlanStepUi): String =
        "[过程干预] 请优先推进步骤 #${step.index}「${step.title}」，其余非依赖步骤暂缓。"

    fun noteForStep(step: PlanStepUi, note: String): String {
        val clean = note.trim()
        return if (clean.isEmpty()) {
            "[过程干预] 请汇报步骤 #${step.index}「${step.title}」的当前进展与风险。"
        } else {
            "[过程干预 · 步骤 #${step.index}「${step.title}」] $clean"
        }
    }
}

/**
 * 计划时间线与过程干预面板（净室借鉴 dsh-Go `#3599`）：
 * 点开任务步骤后，可在当前计划任意步骤上生成「在此暂停 / 优先执行 / 附带留言」干预指令填入发送区。
 */
@Composable
internal fun PlanTimelineInterventionSheet(
    goal: String,
    steps: List<PlanStepUi>,
    initialSelectedIndex: Int?,
    onIntervene: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (steps.isEmpty()) return
    val context = LocalContext.current
    val fallbackIndex = remember(steps, initialSelectedIndex) {
        initialSelectedIndex?.coerceIn(0, steps.lastIndex)
            ?: steps.indexOfFirst { !it.isCompleted }.takeIf { it >= 0 }
            ?: 0
    }
    var selectedIdx by remember(steps) { mutableIntStateOf(fallbackIndex) }
    val selectedStep = steps[selectedIdx.coerceIn(0, steps.lastIndex)]
    var noteDraft by remember { mutableStateOf("") }

    PlainBackdropModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("计划时间线 · 过程干预", style = RuntimeTheme.typography.titleLarge)
                Text(
                    text = goal.ifBlank { "当前任务计划（点击步骤切换目标）" },
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(steps, key = { idx, step -> "${idx}_${step.index}" }) { idx, step ->
                    val isSelected = idx == selectedIdx
                    val bg = if (isSelected) {
                        RuntimeTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        RuntimeTheme.colorScheme.surfaceContainerLow
                    }
                    Surface(
                        shape = RuntimeTheme.shapes.small,
                        color = bg,
                        border = if (isSelected) BorderStroke(1.dp, RuntimeTheme.colorScheme.primary) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                TaiXuHaptics.tap(context)
                                selectedIdx = idx
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "#${step.index}",
                                style = RuntimeTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (step.isCompleted) RuntimeTheme.colorScheme.onSurfaceVariant else RuntimeTheme.colorScheme.primary,
                            )
                            Text(
                                text = step.title,
                                style = RuntimeTheme.typography.bodySmall,
                                color = if (step.isCompleted) RuntimeTheme.colorScheme.onSurfaceVariant else RuntimeTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (step.isCompleted) "已完成" else "待执行",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                RuntimeOutlinedButton(
                    onClick = {
                        TaiXuHaptics.tap(context)
                        onIntervene(PlanInterventionFormatter.pauseAtStep(selectedStep))
                        onDismiss()
                    },
                ) { Text("在此暂停") }
                RuntimeOutlinedButton(
                    onClick = {
                        TaiXuHaptics.tap(context)
                        onIntervene(PlanInterventionFormatter.prioritizeStep(selectedStep))
                        onDismiss()
                    },
                ) { Text("优先执行") }
            }

            RuntimeFilledTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it },
                labelText = "给步骤 #${selectedStep.index} 留言或补充要求",
                placeholder = { Text("输入说明（如：先只改只读检查，不要覆盖配置）") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
            )
            RuntimeButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    TaiXuHaptics.tap(context)
                    onIntervene(PlanInterventionFormatter.noteForStep(selectedStep, noteDraft))
                    onDismiss()
                },
            ) {
                Text("生成干预指令并填入输入框")
            }
        }
    }
}
