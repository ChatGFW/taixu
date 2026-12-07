package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun BotDirectSessionsDialog(
    sessions: List<HarnessSessionEntity>,
    activeSessionId: String,
    yesterdayLabel: String,
    onDismiss: () -> Unit,
    onCreateNew: () -> Unit,
    onSelect: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<HarnessSessionEntity?>(null) }
    var renameText by rememberSaveable { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<HarnessSessionEntity?>(null) }
    val scrollState = rememberScrollState()

    val filtered = remember(sessions, query) {
        val term = query.trim()
        if (term.isEmpty()) sessions else sessions.filter { it.title.contains(term, ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        title = stringResource(R.string.fbot_dm_sessions_count, sessions.size),
        scrollState = scrollState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BotSheetActionButton(
                text = stringResource(R.string.fbot_dm_new_session),
                leadingIcon = RuntimeIconName.Plus,
                primary = true,
                onClick = {
                    onCreateNew()
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (sessions.size > 4 || query.isNotEmpty()) {
                BotSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "搜索对话标题…",
                )
            }

            filtered.forEach { session ->
                val active = session.id == activeSessionId
                RuntimeCard(
                    onClick = {
                        onSelect(session.id)
                        onDismiss()
                    },
                    containerColor = if (active) {
                        RuntimeTheme.colorScheme.primary.copy(alpha = 0.09f)
                    } else {
                        RuntimeTheme.colorScheme.surfaceContainerLow
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = session.title.ifBlank { stringResource(R.string.fbot_dm_sessions) },
                                    style = RuntimeTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (active) {
                                    StatusBadge(stringResource(R.string.fbot_dm_session_active))
                                }
                            }
                            Text(
                                text = separatorLabel(session.updatedAt, yesterdayLabel),
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RuntimeIconButton(
                            onClick = {
                                renameTarget = session
                                renameText = session.title
                            },
                            modifier = Modifier.size(34.dp),
                            contentDescription = stringResource(R.string.fbot_dm_rename_session),
                        ) {
                            RuntimeIcon(RuntimeIconName.Edit, Modifier.size(17.dp))
                        }
                        RuntimeIconButton(
                            onClick = { deleteTarget = session },
                            modifier = Modifier.size(34.dp),
                            contentDescription = stringResource(R.string.fbot_dm_delete_session),
                        ) {
                            RuntimeIcon(
                                RuntimeIconName.Trash,
                                Modifier.size(17.dp),
                                tint = RuntimeTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        RuntimeAlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.fbot_dm_rename_session)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    RuntimeFilledTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        placeholder = { Text(stringResource(R.string.fbot_dm_rename_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                RuntimeTextButton(
                    onClick = {
                        onRename(target.id, renameText)
                        renameTarget = null
                    },
                    enabled = renameText.trim().isNotEmpty(),
                ) { Text(stringResource(R.string.fbot_save)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }

    deleteTarget?.let { target ->
        RuntimeAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.fbot_dm_delete_session)) },
            text = { Text(stringResource(R.string.fbot_dm_delete_session_confirm, target.title)) },
            confirmButton = {
                RuntimeTextButton(
                    onClick = {
                        onDelete(target.id)
                        deleteTarget = null
                    },
                ) { Text(stringResource(R.string.fbot_delete)) }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}
