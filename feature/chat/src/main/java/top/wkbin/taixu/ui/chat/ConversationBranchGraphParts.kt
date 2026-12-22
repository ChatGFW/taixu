package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranchTreeService
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeTextButton as TextButton
import top.wkbin.taixu.ui.miuix.ButtonDefaults
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

internal sealed interface BranchNodeDialog {
    data class Rename(val laneName: String, val current: String) : BranchNodeDialog
    data class Child(val parentLane: String) : BranchNodeDialog
    data class Delete(val laneName: String, val name: String) : BranchNodeDialog
}

@Composable
internal fun BranchNodeActions(
    node: BranchTreeNode,
    isRoot: Boolean,
    running: Boolean,
    onSwitch: () -> Unit,
    onRename: () -> Unit,
    onCreateChild: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!node.isCurrent) TextButton(onClick = onSwitch, enabled = !running) { Text(stringResource(R.string.chat_branch_enter)) }
            TextButton(onClick = onRename) { Text(stringResource(R.string.chat_branch_rename)) }
            TextButton(onClick = onCreateChild, enabled = !running) { Text(stringResource(R.string.chat_branch_new_child)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!isRoot && !node.isCurrent) {
                TextButton(onClick = onDelete, enabled = !running && !node.isBusy) {
                    Text(stringResource(R.string.chat_branch_delete))
                }
            }
        }
    }
}

@Composable
internal fun BranchNodeDialogHost(
    dialog: BranchNodeDialog,
    rootTitle: String,
    onDismiss: () -> Unit,
    onRename: (String, String) -> Unit,
    onCreateChild: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    when (dialog) {
        is BranchNodeDialog.Rename -> {
            var value by remember(dialog) { mutableStateOf(dialog.current) }
            ModeInputDialog(
                title = stringResource(R.string.chat_branch_rename),
                description = stringResource(R.string.chat_branch_name),
                value = value,
                onChange = { value = it.take(48) },
                confirmLabel = stringResource(R.string.chat_branch_rename),
                confirmEnabled = value.isNotBlank(),
                onDismiss = onDismiss,
                onConfirm = { onRename(dialog.laneName, value.ifBlank { dialog.current }) },
            )
        }
        is BranchNodeDialog.Child -> {
            var value by remember(dialog) { mutableStateOf("") }
            ModeInputDialog(
                title = stringResource(R.string.chat_branch_new_child),
                description = stringResource(R.string.chat_create_branch_description),
                value = value,
                onChange = { value = it.take(48) },
                confirmLabel = stringResource(R.string.chat_create_and_switch),
                confirmEnabled = true,
                onDismiss = onDismiss,
                onConfirm = { onCreateChild(dialog.parentLane, value.ifBlank { ConversationBranchTreeService.DEFAULT_BRANCH_NAME }) },
            )
        }
        is BranchNodeDialog.Delete -> {
            RuntimeAlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.chat_branch_delete)) },
                text = { Text(stringResource(R.string.chat_branch_delete_desc, dialog.name)) },
                confirmButton = {
                    TextButton(
                        onClick = { onDelete(dialog.laneName) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RuntimeTheme.colorScheme.error,
                            contentColor = RuntimeTheme.colorScheme.onError,
                        ),
                    ) { Text(stringResource(R.string.chat_branch_delete), color = RuntimeTheme.colorScheme.onError) }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
            )
        }
    }
}

@Composable
private fun ModeInputDialog(
    title: String,
    description: String,
    value: String,
    onChange: (String) -> Unit,
    confirmLabel: String,
    confirmEnabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(description, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                RuntimeFilledTextField(
                    value = value,
                    onValueChange = onChange,
                    labelText = title,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}
