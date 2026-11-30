package top.wkbin.taixu.ui.workflow

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import top.wkbin.taixu.core.model.workflow.WorkflowNodeType
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors

data class NodeVisualTheme(
    val accentColor: Color,
    val icon: RuntimeIconName,
    val tag: String,
)

@Composable
fun WorkflowNodeType.visualTheme(): NodeVisualTheme {
    val sem = semanticColors()
    return when (this) {
        WorkflowNodeType.PLUGIN_ACTION -> NodeVisualTheme(sem.agent, RuntimeIconName.Extension, "插件动作")
        WorkflowNodeType.TRIGGER -> NodeVisualTheme(sem.success, RuntimeIconName.Play, "触发器")
        WorkflowNodeType.BASH_COMMAND -> NodeVisualTheme(sem.info, RuntimeIconName.Terminal, "Shell 命令")
        WorkflowNodeType.PROCESS_SERVICE -> NodeVisualTheme(RuntimeTheme.colorScheme.primary, RuntimeIconName.Server, "常驻服务")
        WorkflowNodeType.AGENT_INFERENCE -> NodeVisualTheme(sem.agent, RuntimeIconName.Sparkles, "AI 推理")
        WorkflowNodeType.SUBAGENT_DELEGATE -> NodeVisualTheme(sem.categorical[10], RuntimeIconName.Hub, "子智能体")
        WorkflowNodeType.TAIXU_BUILD -> NodeVisualTheme(sem.warning, RuntimeIconName.Package, "离线构建")
        WorkflowNodeType.CONDITION_BRANCH -> NodeVisualTheme(sem.categorical[3], RuntimeIconName.GitBranch, "条件分支")
        WorkflowNodeType.HUMAN_APPROVAL -> NodeVisualTheme(RuntimeTheme.colorScheme.error, RuntimeIconName.Alert, "人工把关")
        WorkflowNodeType.HOST_ACTION -> NodeVisualTheme(sem.categorical[8], RuntimeIconName.Android, "宿主系统")
        WorkflowNodeType.DELAY -> NodeVisualTheme(RuntimeTheme.colorScheme.onSurfaceVariant, RuntimeIconName.Alarm, "延时等待")
        WorkflowNodeType.SET_VARIABLE -> NodeVisualTheme(sem.code, RuntimeIconName.Tune, "设置变量")
        WorkflowNodeType.TERMINAL_OUTPUT -> NodeVisualTheme(sem.categorical[5], RuntimeIconName.Check, "结果输出")
    }
}
