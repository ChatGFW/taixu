package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.BotSecretMeta
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.harness.AskUserQuestions
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun BotUnifiedInboxDialog(
    state: BotUnifiedInboxState,
    onDismiss: () -> Unit,
    onResolveApproval: (String, Boolean) -> Unit,
    onAnswerQuestion: (String, String) -> Unit,
    onFulfillSecret: (BotSecretMeta, String, Boolean) -> Unit,
    onDismissSecret: (String) -> Unit,
    onOpenBot: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
) {
    var activeApproval by remember { mutableStateOf<BotPendingApprovalItem?>(null) }
    var activeSecret by remember { mutableStateOf<BotSecretMeta?>(null) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val scrollState = rememberScrollState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        title = stringResource(R.string.fbot_inbox_title),
        scrollState = scrollState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    stringResource(R.string.fbot_inbox_filter_all) to state.totalCount,
                    stringResource(R.string.fbot_inbox_filter_approvals) to state.approvals.size,
                    stringResource(R.string.fbot_inbox_filter_secrets) to state.secretRequests.size,
                    stringResource(R.string.fbot_inbox_filter_blocked) to state.blockedAssignments.size,
                ).forEachIndexed { idx, (label, count) ->
                    RuntimeFilterChip(
                        selected = filter == idx,
                        onClick = { filter = idx },
                        label = { Text(if (count > 0) "$label ($count)" else label) },
                    )
                }
            }

            val showApprovals = (filter == 0 || filter == 1) && state.approvals.isNotEmpty()
            val showSecrets = (filter == 0 || filter == 2) && state.secretRequests.isNotEmpty()
            val showBlocked = (filter == 0 || filter == 3) && state.blockedAssignments.isNotEmpty()

            if (!showApprovals && !showSecrets && !showBlocked) {
                EmptyPanel(
                    icon = RuntimeIconName.Checklist,
                    title = stringResource(R.string.fbot_inbox_title),
                    description = stringResource(R.string.fbot_inbox_empty),
                )
            }

            if (showApprovals) {
                Text(
                    stringResource(R.string.fbot_inbox_approvals_section, state.approvals.size),
                    style = RuntimeTheme.typography.titleSmall,
                )
                state.approvals.forEach { item ->
                    val isQuestion = item.request.toolName == AskUserQuestions.TOOL_NAME
                    RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                item.botName,
                                style = RuntimeTheme.typography.labelMedium,
                                color = RuntimeTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (isQuestion) stringResource(R.string.fbot_question_title) else item.request.summary,
                                style = RuntimeTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val gid = item.groupId
                                val bid = item.botId
                                if (gid != null) {
                                    RuntimeTextButton(onClick = { onDismiss(); onOpenGroup(gid) }) {
                                        Text(stringResource(R.string.fbot_inbox_open_group))
                                    }
                                } else if (bid != null) {
                                    RuntimeTextButton(onClick = { onDismiss(); onOpenBot(bid) }) {
                                        Text(stringResource(R.string.fbot_inbox_open_bot))
                                    }
                                }
                                RuntimeFilledTonalButton(onClick = { activeApproval = item }) {
                                    Text(stringResource(R.string.fbot_inbox_handle))
                                }
                            }
                        }
                    }
                }
            }

            if (showSecrets) {
                Text(
                    stringResource(R.string.fbot_inbox_secrets_section, state.secretRequests.size),
                    style = RuntimeTheme.typography.titleSmall,
                )
                state.secretRequests.forEach { meta ->
                    RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "\$TAIXU_SECRET_${meta.name}",
                                style = RuntimeTheme.typography.titleSmall,
                                color = RuntimeTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (meta.purpose.isNotBlank()) {
                                Text(
                                    meta.purpose,
                                    style = RuntimeTheme.typography.bodySmall,
                                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RuntimeTextButton(onClick = { onDismissSecret(meta.name) }) {
                                    Text(stringResource(R.string.fbot_reject_action))
                                }
                                RuntimeFilledTonalButton(onClick = { activeSecret = meta }) {
                                    Text(stringResource(R.string.fbot_inbox_fill_secret))
                                }
                            }
                        }
                    }
                }
            }

            if (showBlocked) {
                Text(
                    stringResource(R.string.fbot_inbox_blocked_section, state.blockedAssignments.size),
                    style = RuntimeTheme.typography.titleSmall,
                )
                state.blockedAssignments.forEach { task ->
                    RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "${task.botName} · ${task.status.name}",
                                style = RuntimeTheme.typography.labelMedium,
                                color = RuntimeTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                task.error ?: task.summary ?: task.task,
                                style = RuntimeTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val gid = task.groupId
                            if (gid != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    RuntimeFilledTonalButton(onClick = { onDismiss(); onOpenGroup(gid) }) {
                                        Text(stringResource(R.string.fbot_inbox_open_group))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    activeApproval?.let { item ->
        GroupApprovalDialog(
            request = item.request,
            onDismiss = { activeApproval = null },
            onDecide = { approved ->
                onResolveApproval(item.request.id, approved)
                activeApproval = null
            },
            onAnswer = { answersJson ->
                onAnswerQuestion(item.request.id, answersJson)
                activeApproval = null
            },
        )
    }

    activeSecret?.let { meta ->
        SecretFulfillDialog(
            meta = meta,
            onDismiss = { activeSecret = null },
            onConfirm = { rawValue, onlyThisBot ->
                onFulfillSecret(meta, rawValue, onlyThisBot)
                activeSecret = null
            },
        )
    }
}

@Composable
private fun SecretFulfillDialog(
    meta: BotSecretMeta,
    onDismiss: () -> Unit,
    onConfirm: (rawValue: String, onlyThisBot: Boolean) -> Unit,
) {
    var rawValue by remember(meta.name) { mutableStateOf("") }
    var onlyThisBot by remember(meta.name) { mutableStateOf(meta.scopeBotId != null) }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.fbot_secret_dialog_title, meta.name)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (meta.purpose.isNotBlank()) {
                    Text(
                        meta.purpose,
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RuntimeFilledTextField(
                    value = rawValue,
                    onValueChange = { rawValue = it },
                    labelText = stringResource(R.string.fbot_secret_value_label),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (meta.requestedByBotId != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            stringResource(
                                if (onlyThisBot) R.string.fbot_secret_scope_private else R.string.fbot_secret_scope_shared,
                            ),
                            style = RuntimeTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        RuntimeSwitch(checked = onlyThisBot, onCheckedChange = { onlyThisBot = it })
                    }
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(
                enabled = rawValue.isNotBlank(),
                onClick = { onConfirm(rawValue, onlyThisBot) },
            ) {
                Text(stringResource(R.string.fbot_secret_save))
            }
        },
        dismissButton = {
            RuntimeTextButton(onClick = onDismiss) {
                Text(stringResource(R.string.fbot_cancel))
            }
        },
    )
}
