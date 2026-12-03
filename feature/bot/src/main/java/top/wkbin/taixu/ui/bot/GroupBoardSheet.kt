package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupTodoItem
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSegmentedControl
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun GroupBoardSheet(
    todos: List<GroupTodoItem>,
    members: List<Bot>,
    groupMemory: String,
    teamMemory: String,
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onAddTodo: (String) -> Unit,
    onToggleTodo: (String, Boolean) -> Unit,
    onRemoveTodo: (String) -> Unit,
    onClearCompleted: () -> Unit,
) {
    var tab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab) }
    var draft by rememberSaveable { mutableStateOf("") }
    val doneCount = remember(todos) { todos.count { it.done } }
    val memberNames = remember(members) { members.associate { it.id to it.name } }
    val scrollState = rememberScrollState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        title = stringResource(R.string.fbot_board_title),
        scrollState = scrollState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RuntimeSegmentedControl(
                options = listOf(
                    stringResource(R.string.fbot_board_tab_todos, doneCount, todos.size),
                    stringResource(R.string.fbot_board_tab_memory),
                ),
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )

            if (tab == 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuntimeFilledTextField(
                        value = draft,
                        onValueChange = { draft = it.take(180) },
                        placeholder = { Text(stringResource(R.string.fbot_board_todo_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    RuntimeButton(
                        enabled = draft.isNotBlank(),
                        onClick = {
                            onAddTodo(draft.trim())
                            draft = ""
                        },
                    ) {
                        Text(stringResource(R.string.fbot_board_todo_add))
                    }
                }

                if (doneCount > 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        RuntimeTextButton(onClick = onClearCompleted) {
                            Text(stringResource(R.string.fbot_board_todo_clear_done))
                        }
                    }
                }

                if (todos.isEmpty()) {
                    EmptyPanel(
                        icon = RuntimeIconName.Checklist,
                        title = stringResource(R.string.fbot_board_title),
                        description = stringResource(R.string.fbot_board_todo_empty),
                    )
                } else {
                    todos.forEach { item ->
                        RuntimeCard(
                            onClick = { onToggleTodo(item.id, !item.done) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RuntimeIcon(
                                    if (item.done) RuntimeIconName.Check else RuntimeIconName.Checklist,
                                    Modifier.size(18.dp),
                                    tint = if (item.done) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        item.title,
                                        style = RuntimeTheme.typography.bodyMedium.copy(
                                            textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None,
                                        ),
                                        color = if (item.done) RuntimeTheme.colorScheme.onSurfaceVariant else RuntimeTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val ownerName = item.assigneeBotId?.let { memberNames[it] }
                                    if (!ownerName.isNullOrBlank()) {
                                        StatusBadge(ownerName)
                                    }
                                }
                                RuntimeIconButton(
                                    onClick = { onRemoveTodo(item.id) },
                                    contentDescription = stringResource(R.string.fbot_delete),
                                ) {
                                    RuntimeIcon(
                                        RuntimeIconName.Trash,
                                        Modifier.size(16.dp),
                                        tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val hasGroup = groupMemory.isNotBlank()
                val hasTeam = teamMemory.isNotBlank()
                if (!hasGroup && !hasTeam) {
                    EmptyPanel(
                        icon = RuntimeIconName.Brain,
                        title = stringResource(R.string.fbot_board_tab_memory),
                        description = stringResource(R.string.fbot_board_memory_empty),
                    )
                } else {
                    if (hasGroup) {
                        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    stringResource(R.string.fbot_board_group_memory_header),
                                    style = RuntimeTheme.typography.titleSmall,
                                    color = RuntimeTheme.colorScheme.primary,
                                )
                                Text(
                                    groupMemory.trim(),
                                    style = RuntimeTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    if (hasTeam) {
                        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    stringResource(R.string.fbot_board_team_memory_header),
                                    style = RuntimeTheme.typography.titleSmall,
                                    color = RuntimeTheme.colorScheme.primary,
                                )
                                Text(
                                    teamMemory.trim(),
                                    style = RuntimeTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
