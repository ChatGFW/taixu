package top.wkbin.taixu.ui.git

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.git.R
import top.wkbin.taixu.ui.components.LocalRuntimeWidthClass
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeWidthClass
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.components.rememberRuntimeCompactHeight
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
import top.wkbin.taixu.ui.miuix.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

// ----------------------------------------------------------------------
// 改动页签：选文件暂存 → AI/手写 message → 提交
// ----------------------------------------------------------------------

@Composable
internal fun ChangesTab(
    state: GitUiState,
    onToggleStage: (GitManager.GitFileChange) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    onDiscard: (GitManager.GitFileChange) -> Unit,
    loadDiff: suspend (GitManager.GitFileChange) -> GitChangeDiff,
    onCommit: (String) -> Unit,
    onCommitAndPush: (String) -> Unit,
    onGenerateMessage: () -> Unit,
    onMessageChange: (String) -> Unit,
) {
    // message 草稿来自 ViewModel：返回聊天页后 AI 生成的结果不丢
    val message = state.commitMessageDraft
    val staged = state.changes.filter { it.staged }
    val conflicts = state.changes.filter { it.changeType == GitManager.ChangeType.CONFLICT }
    val unstaged = state.changes.filter { !it.staged && it.changeType != GitManager.ChangeType.CONFLICT }
    val stagedCount = staged.size
    val canCommit = !state.busy && conflicts.isEmpty() && stagedCount > 0 && message.isNotBlank()
    var diffTarget by remember(state.projectPath) { mutableStateOf<GitManager.GitFileChange?>(null) }
    diffTarget?.let { change ->
        GitChangeDiffDialog(change, loadDiff = { loadDiff(change) }, onDismiss = { diffTarget = null })
    }

    val isExpanded = LocalRuntimeWidthClass.current == RuntimeWidthClass.Expanded
    val compactHeight = rememberRuntimeCompactHeight()
    if (isExpanded) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom)),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ChangesFileList(
                state = state, staged = staged, conflicts = conflicts, unstaged = unstaged,
                modifier = Modifier.weight(1.15f).fillMaxSize(),
                contentPadding = PaddingValues(0.dp),
                onToggleStage = onToggleStage, onStageAll = onStageAll, onUnstageAll = onUnstageAll,
                onDiscard = onDiscard, onDiff = { diffTarget = it },
            )
            Column(Modifier.weight(0.85f).verticalScroll(rememberScrollState())) {
                RuntimeCard(
                    containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
                    contentPadding = PaddingValues(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CommitComposerContent(
                        state = state, message = message, stagedCount = stagedCount, canCommit = canCommit,
                        maxLines = 5, onMessageChange = onMessageChange, onGenerateMessage = onGenerateMessage,
                        onCommit = onCommit, onCommitAndPush = onCommitAndPush,
                    )
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            ChangesFileList(
                state = state, staged = staged, conflicts = conflicts, unstaged = unstaged,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
                onToggleStage = onToggleStage, onStageAll = onStageAll, onUnstageAll = onUnstageAll,
                onDiscard = onDiscard, onDiff = { diffTarget = it },
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(RuntimeTheme.colorScheme.surfaceContainerLow, 16.dp, 16.dp, 0.dp, 0.dp)
                    .padding(runtimeContentPadding(top = if (compactHeight) 8.dp else 12.dp, bottom = if (compactHeight) 8.dp else 12.dp)),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 8.dp else 10.dp),
            ) {
                CommitComposerContent(
                    state = state, message = message, stagedCount = stagedCount, canCommit = canCommit,
                    maxLines = if (compactHeight) 2 else 4, onMessageChange = onMessageChange,
                    onGenerateMessage = onGenerateMessage, onCommit = onCommit, onCommitAndPush = onCommitAndPush,
                )
            }
        }
    }
}

@Composable
private fun ChangesFileList(
    state: GitUiState,
    staged: List<GitManager.GitFileChange>,
    conflicts: List<GitManager.GitFileChange>,
    unstaged: List<GitManager.GitFileChange>,
    modifier: Modifier,
    contentPadding: PaddingValues,
    onToggleStage: (GitManager.GitFileChange) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    onDiscard: (GitManager.GitFileChange) -> Unit,
    onDiff: (GitManager.GitFileChange) -> Unit,
) {
    LazyColumn(
        modifier = modifier.runtimeListScrollEffects(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.changes.isEmpty()) {
            item { EmptyHint(stringResource(R.string.fgit_no_changes)) }
        } else {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuntimeSectionTitle(
                        stringResource(R.string.fgit_staged_count, staged.size, state.changes.distinctBy { it.path }.size),
                        modifier = Modifier.weight(1f),
                    )
                    if (unstaged.isNotEmpty()) {
                        RuntimeFilledTonalButton(onClick = onStageAll, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text(stringResource(R.string.fgit_stage_all), maxLines = 1)
                        }
                    }
                    if (staged.isNotEmpty() && conflicts.isEmpty()) {
                        RuntimeTextButton(onClick = onUnstageAll, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                            Text(stringResource(R.string.fgit_unstage_all), maxLines = 1)
                        }
                    }
                }
            }
            listOf(R.string.fgit_changes_conflicts to conflicts, R.string.fgit_staged to staged, R.string.fgit_changes_unstaged to unstaged).forEach { (title, changes) ->
                if (changes.isNotEmpty()) {
                    item(key = title) { RuntimeSectionTitle(stringResource(title)) }
                    items(changes, key = { "$title:${it.path}" }) { change ->
                        ChangeRow(change = change, enabled = !state.busy, onToggle = { onToggleStage(change) }, onDiscard = { onDiscard(change) }, onDiff = { onDiff(change) })
                    }
                }
            }
        }
    }
}

@Composable
private fun CommitComposerContent(
    state: GitUiState,
    message: String,
    stagedCount: Int,
    canCommit: Boolean,
    maxLines: Int,
    onMessageChange: (String) -> Unit,
    onGenerateMessage: () -> Unit,
    onCommit: (String) -> Unit,
    onCommitAndPush: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuntimeFilledTextField(
                value = message, onValueChange = onMessageChange,
                placeholder = { Text(stringResource(R.string.fgit_message_placeholder), style = RuntimeTheme.typography.bodySmall) },
                textStyle = RuntimeTheme.typography.bodySmall, minLines = 1, maxLines = maxLines, modifier = Modifier.weight(1f),
            )
            if (state.operation == GitOperation.AI_MESSAGE) {
                RuntimeCircularProgressIndicator(Modifier.size(22.dp))
            } else {
                RuntimeFilledTonalButton(
                    onClick = onGenerateMessage, enabled = !state.busy && state.changes.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    RuntimeIcon(RuntimeIconName.Sparkles, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.fgit_ai_message), maxLines = 1)
                }
            }
        }
        RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
            RuntimeButton(onClick = { onCommit(message) }, enabled = canCommit) {
                Text(
                    text = if (state.operation == GitOperation.COMMIT) stringResource(R.string.fgit_committing)
                    else stringResource(if (stagedCount > 0) R.string.fgit_commit_n else R.string.fgit_commit_no_staged, stagedCount),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            RuntimeFilledTonalButton(onClick = { onCommitAndPush(message) }, enabled = canCommit) {
                RuntimeIcon(RuntimeIconName.ArrowUp, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.fgit_commit_push), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ChangeRow(
    change: GitManager.GitFileChange,
    enabled: Boolean,
    onToggle: () -> Unit,
    onDiscard: () -> Unit,
    onDiff: () -> Unit,
) {
    val (typeLabel, typeTint) = when (change.changeType) {
        GitManager.ChangeType.ADDED -> R.string.fgit_change_added to gitSuccessColor()
        GitManager.ChangeType.MODIFIED -> R.string.fgit_change_modified to gitInfoColor()
        GitManager.ChangeType.DELETED -> R.string.fgit_change_deleted to RuntimeTheme.colorScheme.error
        GitManager.ChangeType.UNTRACKED -> R.string.fgit_change_untracked to gitWarningColor()
        GitManager.ChangeType.CONFLICT -> R.string.fgit_change_conflict to RuntimeTheme.colorScheme.error
    }
    val conflict = change.changeType == GitManager.ChangeType.CONFLICT
    RuntimeCard(
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        onClick = if (enabled && !conflict) onDiff else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusBadge(stringResource(typeLabel), typeTint)
            Text(
                text = change.path,
                style = RuntimeTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = RuntimeTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!change.staged && !conflict) {
                RuntimeIconButton(
                    onClick = onDiscard,
                    enabled = enabled,
                    contentDescription = stringResource(R.string.fgit_discard),
                ) {
                    RuntimeIcon(RuntimeIconName.Reverse, Modifier.size(18.dp), RuntimeTheme.colorScheme.error)
                }
            }
            RuntimeIconButton(
                onClick = onToggle,
                enabled = enabled,
                contentDescription = stringResource(
                    when {
                        conflict -> R.string.fgit_stage_resolved
                        change.staged -> R.string.fgit_unstage_file
                        else -> R.string.fgit_stage_file
                    },
                ),
            ) {
                val icon = when {
                    conflict -> RuntimeIconName.Check
                    change.staged -> RuntimeIconName.ChevronDown
                    else -> RuntimeIconName.Plus
                }
                RuntimeIcon(icon, Modifier.size(18.dp))
            }
        }
    }
}
