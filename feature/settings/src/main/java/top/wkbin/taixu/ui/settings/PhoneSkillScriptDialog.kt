package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.harness.skill.PhoneSkillRecord
import top.wkbin.taixu.harness.skill.PhoneSkillScript
import top.wkbin.taixu.harness.skill.SkillPostcondition
import top.wkbin.taixu.harness.skill.SkillStepAction
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun PhoneSkillScriptDialog(
    record: PhoneSkillRecord,
    body: String,
    initialScript: PhoneSkillScript?,
    onRenameParam: (oldName: String, newName: String) -> Result<PhoneSkillScript>,
    onDismiss: () -> Unit,
) {
    var script by remember(record.name, initialScript) { mutableStateOf(initialScript) }
    var showMarkdown by remember(record.name) { mutableStateOf(initialScript == null) }
    var editingParam by remember(record.name) { mutableStateOf<String?>(null) }
    var newParamName by remember(record.name) { mutableStateOf("") }
    var feedback by remember(record.name) { mutableStateOf<Pair<String, Boolean>?>(null) }

    editingParam?.let { oldName ->
        RuntimeAlertDialog(
            onDismissRequest = { editingParam = null },
            title = { Text("重命名参数「$oldName」", fontWeight = FontWeight.Medium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "仅支持字母、数字或下划线（如 keyword、recipient），不可与现有参数重名。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    RuntimeFilledTextField(
                        value = newParamName,
                        onValueChange = { newParamName = it },
                        modifier = Modifier.fillMaxWidth(),
                        labelText = resolveLegacyString("新参数名"),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                RuntimeButton(
                    onClick = {
                        val trimmed = newParamName.trim()
                        onRenameParam(oldName, trimmed)
                            .onSuccess { updated ->
                                script = updated
                                editingParam = null
                                feedback = "参数已重命名为 $trimmed" to false
                            }
                            .onFailure { err ->
                                editingParam = null
                                feedback = (err.message ?: "参数重命名失败") to true
                            }
                    },
                    enabled = newParamName.isNotBlank(),
                ) { Text("确认") }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { editingParam = null }) { Text("取消") }
            },
        )
    }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(record.displayName, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                script?.let { StatusBadge("确定性 ${it.steps.size} 步") }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                feedback?.let { (msg, isError) -> NoticeBanner(text = msg, isError = isError) }
                val currentScript = script
                if (currentScript != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RuntimeOutlinedButton(
                            onClick = { showMarkdown = false },
                            enabled = showMarkdown,
                        ) { Text("确定性脚本") }
                        RuntimeOutlinedButton(
                            onClick = { showMarkdown = true },
                            enabled = !showMarkdown,
                        ) { Text("技能说明文档") }
                    }
                }
                if (currentScript == null || showMarkdown) {
                    Text(
                        body,
                        style = RuntimeTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = RuntimeTheme.colorScheme.onSurface,
                    )
                } else {
                    if (currentScript.apps.isNotEmpty()) {
                        val appSummary = currentScript.apps.joinToString(" · ") { fp ->
                            if (fp.versionCode != null) "${fp.packageName} (v${fp.versionCode})" else fp.packageName
                        }
                        Text(
                            "关联应用：$appSummary",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (currentScript.parameters.isNotEmpty()) {
                        Text(
                            "可绑定参数（${currentScript.parameters.size}）",
                            style = RuntimeTheme.typography.titleSmall,
                        )
                        currentScript.parameters.forEach { param ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .squircleBackground(RuntimeTheme.colorScheme.surfaceContainer, 12.dp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "{{${param.name}}}",
                                        style = RuntimeTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    )
                                    if (param.label.isNotBlank()) {
                                        Text(
                                            param.label,
                                            style = RuntimeTheme.typography.bodySmall,
                                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                RuntimeTextButton(
                                    onClick = {
                                        newParamName = param.name
                                        editingParam = param.name
                                    },
                                ) { Text("重命名") }
                            }
                        }
                    }
                    Text("编译步骤与后置校验", style = RuntimeTheme.typography.titleSmall)
                    currentScript.steps.forEachIndexed { index, step ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .squircleBackground(RuntimeTheme.colorScheme.surfaceContainer, 12.dp)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "${index + 1}. ${describeAction(step.action)}",
                                style = RuntimeTheme.typography.bodySmall,
                                color = RuntimeTheme.colorScheme.onSurface,
                            )
                            Text(
                                "校验：${describeCondition(step.expect)} · 超时 ${step.timeoutMs}ms" +
                                    if (step.optional) " · 可选" else "",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

private fun describeAction(action: SkillStepAction): String = when (action) {
    is SkillStepAction.Launch -> "启动应用 ${action.packageName}"
    is SkillStepAction.Tap -> buildString {
        append(if (action.longPress) "长按 " else if (action.doubleTap) "双击 " else "点击 ")
        append(action.selector.describe())
    }
    is SkillStepAction.TypeText ->
        "向 ${action.selector?.describe() ?: "当前焦点"} 输入 {{${action.paramName}}}"
    is SkillStepAction.Key -> "按键 ${action.key}"
    is SkillStepAction.Swipe -> "滑动 (${action.x1},${action.y1}) → (${action.x2},${action.y2})"
    is SkillStepAction.Wait -> "等待 ${action.durationMs}ms"
}

private fun describeCondition(condition: SkillPostcondition): String = when (condition) {
    is SkillPostcondition.AppForeground -> "前台应用=${condition.packageName}"
    is SkillPostcondition.NodeExists -> "控件出现(${condition.selector.describe()})"
    is SkillPostcondition.NodeGone -> "控件消失(${condition.selector.describe()})"
    is SkillPostcondition.TextEquals -> "文本=${condition.expectedText}"
    SkillPostcondition.ScreenChanged -> "界面发生变化"
    is SkillPostcondition.AllOf -> "满足全部(${condition.conditions.size})"
    is SkillPostcondition.AnyOf -> "满足任一(${condition.conditions.size})"
}
