package top.wkbin.taixu.ui.developer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.shell.CommandResult
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.SectionHeader
import top.wkbin.taixu.ui.developer.LocalizedText as Text
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun DeveloperShellRunnerCard(
    commandInput: String,
    busy: Boolean,
    commandResult: CommandResult?,
    onCommandInputChanged: (String) -> Unit,
    onRunCommand: () -> Unit,
) {
    SectionHeader("命令诊断", "在隔离的 Linux 环境中执行一次性 Shell 命令")
    RuntimeCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(RuntimeIconName.Terminal)
            Column(Modifier.weight(1f)) {
                Text("Shell Runner", style = RuntimeTheme.typography.titleMedium)
                Text("适合快速诊断，不会创建持久终端会话", style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(14.dp))
        RuntimeFilledTextField(
            value = commandInput,
            onValueChange = onCommandInputChanged,
            modifier = Modifier.fillMaxWidth(),
            labelText = resolveLocalizedString("Shell 命令"),
            singleLine = true,
            textStyle = RuntimeTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        )
        Spacer(Modifier.height(10.dp))
        RuntimeButton(onClick = onRunCommand, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            RuntimeIcon(RuntimeIconName.Play, Modifier.size(18.dp))
            Spacer(Modifier.size(7.dp))
            Text("执行命令")
        }
        commandResult?.let { result ->
            Spacer(Modifier.height(14.dp))
            val sem = semanticColors()
            Column(
                Modifier.fillMaxWidth().squircleBackground(sem.terminalSurface, 16.dp).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "exit ${result.exitCode}  •  ${result.durationMs} ms",
                    style = RuntimeTheme.typography.labelMedium,
                    color = if (result.exitCode == 0) sem.success else RuntimeTheme.colorScheme.error,
                )
                Text(
                    result.stdout.ifBlank { "(no stdout)" },
                    style = RuntimeTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = sem.terminalText,
                )
                if (result.stderr.isNotBlank()) {
                    Text(
                        result.stderr,
                        style = RuntimeTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = RuntimeTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
