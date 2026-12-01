package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.GroupChat
import top.wkbin.taixu.core.model.bot.GroupReplyMode
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeArrowPreference
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.core.model.bot.Bot

@Composable
internal fun GroupInfoDialog(
    group: GroupChat,
    members: List<Bot> = emptyList(),
    deleting: Boolean,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        description: String,
        background: String,
        replyMode: GroupReplyMode,
        unifiedApprovalMode: String?,
    ) -> Unit,
    onDelete: () -> Unit,
    onManageMembers: () -> Unit,
    onClearMessages: () -> Unit,
    onManageTeam: () -> Unit = {},
    onManageBudget: () -> Unit = {},
    onManageGovernance: () -> Unit = {},
    onImportTeam: () -> Unit = {},
    onTransferAdmin: (String) -> Unit = {},
) {
    var name by rememberSaveable(group.id) { mutableStateOf(group.name) }
    var description by rememberSaveable(group.id) { mutableStateOf(group.description) }
    var background by rememberSaveable(group.id) {
        mutableStateOf(group.background.ifBlank { "default" })
    }
    var replyMode by rememberSaveable(group.id) { mutableStateOf(group.replyMode) }
    var unifiedApprovalMode by rememberSaveable(group.id) { mutableStateOf(group.unifiedApprovalMode) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showTransfer by rememberSaveable { mutableStateOf(false) }
    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.fbot_group_info)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RuntimeFilledTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    labelText = stringResource(R.string.fbot_group_name),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                RuntimeFilledTextField(
                    value = description,
                    onValueChange = { description = it.take(200) },
                    labelText = stringResource(R.string.fbot_group_desc),
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.fbot_reply_mode),
                    style = RuntimeTheme.typography.labelMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GroupReplyMode.entries.forEach { mode ->
                        RuntimeFilterChip(
                            selected = replyMode == mode,
                            onClick = { replyMode = mode },
                            label = { Text(replyModeLabel(mode)) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.fbot_reply_mode_hint),
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                BackgroundStyleRow(background) { background = it }
                UnifiedApprovalModeRow(unifiedApprovalMode) { unifiedApprovalMode = it }
                HorizontalDivider(Modifier.padding(vertical = 4.dp, horizontal = 0.dp))
                val rowMargin = PaddingValues(horizontal = 0.dp, vertical = 12.dp)
                RuntimeArrowPreference(
                    title = stringResource(R.string.fbot_manage_members),
                    onClick = onManageMembers,
                    enabled = !deleting && group.teamGroupId == null,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = "移交管理员",
                    onClick = { showTransfer = true },
                    enabled = !deleting && group.teamGroupId == null && members.count { it.id != group.adminBotId } > 0,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = "引用团队组",
                    onClick = onImportTeam,
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = "本群审议记录",
                    onClick = onManageGovernance,
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = "查看团队架构",
                    onClick = onManageTeam,
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = stringResource(R.string.fbot_budget_title),
                    onClick = onManageBudget,
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = stringResource(R.string.fbot_clear_messages),
                    onClick = onClearMessages,
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
                RuntimeArrowPreference(
                    title = stringResource(R.string.fbot_group_disband),
                    onClick = { confirmDelete = true },
                    enabled = !deleting,
                    insideMargin = rowMargin,
                )
            }
        },
        confirmButton = {
            RuntimeTextButton(
                onClick = { onSave(name, description, background, replyMode, unifiedApprovalMode) },
                enabled = name.isNotBlank() && !deleting,
            ) { Text(stringResource(R.string.fbot_save)) }
        },
        dismissButton = {
            RuntimeTextButton(onClick = onDismiss) { Text(stringResource(R.string.fbot_cancel)) }
        },
    )
    if (showTransfer) {
        GroupAdminTransferDialog(
            members = members,
            currentAdminId = group.adminBotId,
            onTransfer = {
                showTransfer = false
                onTransferAdmin(it)
            },
            onDismiss = { showTransfer = false },
        )
    }
    if (confirmDelete) {
        RuntimeAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.fbot_group_disband)) },
            text = { Text(stringResource(R.string.fbot_group_disband_confirm)) },
            confirmButton = {
                RuntimeTextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    enabled = !deleting,
                    colors = top.wkbin.taixu.ui.miuix.ButtonDefaults.buttonColors(
                        containerColor = RuntimeTheme.colorScheme.error,
                        contentColor = RuntimeTheme.colorScheme.onError,
                    ),
                ) { Text(stringResource(R.string.fbot_delete), color = RuntimeTheme.colorScheme.onError) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}

@Composable
private fun replyModeLabel(mode: GroupReplyMode): String = when (mode) {
    GroupReplyMode.ADMIN_FIRST -> stringResource(R.string.fbot_reply_mode_admin)
    GroupReplyMode.ALL_MEMBERS -> stringResource(R.string.fbot_reply_mode_all)
}
