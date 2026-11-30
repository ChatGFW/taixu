package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAssignmentStatus
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
import androidx.compose.foundation.shape.CircleShape

/** 群聊「工作」面板：成员实时状态 + 持久化委派进度，支持展开详情与取消。 */
@Composable
internal fun GroupWorkDialog(
    assignments: List<BotAssignment>,
    members: List<Bot>,
    messages: List<GroupMessage>,
    onDismiss: () -> Unit,
    onCancel: (String) -> Unit,
    onContinue: suspend (String, String, String) -> Unit,
) {
    var continueTarget by rememberSaveable { mutableStateOf<String?>(null) }
    assignments.firstOrNull { it.id == continueTarget }?.let { task ->
        GroupAssignmentContinueDialog(task, { continueTarget = null }, onContinue)
    }
    val running = assignments.count { it.status.isActive }
    val finished = assignments.size - running
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val runningByBot = remember(assignments) {
        assignments.filter { it.status.isActive }.associateBy { it.botId }
    }
    val streamingByTask = remember(messages) {
        messages.filter { it.isStreaming && it.delegatedTaskId != null }.associateBy { it.delegatedTaskId }
    }
    val streamingByBot = remember(messages) {
        messages.filter { it.isStreaming }.associateBy { it.senderId }
    }
    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.fbot_work_title))
                Text(
                    stringResource(R.string.fbot_work_summary, running, finished),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 480.dp).runtimeListScrollEffects(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "members-title") {
                    SectionTitle(stringResource(R.string.fbot_work_members_live))
                }
                if (members.isEmpty()) {
                    item(key = "members-empty") {
                        Text(
                            stringResource(R.string.fbot_work_empty),
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(members, key = { "member:${it.id}" }) { bot ->
                        MemberStatusRow(
                            bot = bot,
                            assignment = runningByBot[bot.id],
                            streaming = streamingByBot[bot.id],
                        )
                    }
                }
                item(key = "assignments-title") {
                    SectionTitle(stringResource(R.string.fbot_work_assignments))
                }
                if (assignments.isEmpty()) {
                    item(key = "assignments-empty") {
                        Text(
                            stringResource(R.string.fbot_work_empty),
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(assignments, key = { "assignment:${it.id}" }) { assignment ->
                        WorkCard(
                            assignment = assignment,
                            liveText = if (assignment.status == BotAssignmentStatus.RUNNING) {
                                liveStatusText(streamingByTask[assignment.id], assignment)
                            } else {
                                null
                            },
                            now = now,
                            onCancel = onCancel,
                            onContinue = { continueTarget = it.id },
                        )
                    }
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(onClick = onDismiss) { Text(stringResource(R.string.fbot_close)) }
        },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = RuntimeTheme.typography.labelLarge,
        color = RuntimeTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun MemberStatusRow(
    bot: Bot,
    assignment: BotAssignment?,
    streaming: GroupMessage?,
) {
    val active = assignment != null || streaming != null
    val status = liveStatusText(streaming, assignment)
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val avatarState = when {
            assignment?.status == BotAssignmentStatus.BLOCKED -> BotAvatarState.BLOCKED
            assignment?.status == BotAssignmentStatus.FAILED -> BotAvatarState.FAILED
            assignment?.status == BotAssignmentStatus.COMPLETED -> BotAvatarState.SUCCESS
            streaming != null && streaming.steps.any { it.success == null } -> BotAvatarState.EXECUTING
            streaming != null && streaming.reasoning.isNotBlank() && streaming.content.isBlank() -> BotAvatarState.THINKING
            active -> BotAvatarState.ACTIVE
            else -> BotAvatarState.IDLE
        }
        BotAvatar(bot, 30.dp, active = active, state = avatarState)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = bot.name,
                    style = RuntimeTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (bot.isMainBot) {
                    Text(
                        text = " · ${stringResource(R.string.fbot_main_bot)}",
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.primary,
                    )
                }
            }
            if (status != null) {
                Text(
                    text = status,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            assignment?.let {
                Text(
                    text = it.title,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (active) {
            RuntimeCircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        } else {
            Text(
                text = stringResource(R.string.fbot_member_idle),
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
internal fun WorkCard(
    assignment: BotAssignment,
    liveText: String?,
    now: Long,
    onCancel: (String) -> Unit,
    onContinue: (BotAssignment) -> Unit,
) {
    var expanded by rememberSaveable(assignment.id) { mutableStateOf(false) }
    val statusColor = when (assignment.status) {
        BotAssignmentStatus.QUEUED, BotAssignmentStatus.RUNNING, BotAssignmentStatus.WAITING_CHILDREN -> RuntimeTheme.colorScheme.primary
        BotAssignmentStatus.BLOCKED, BotAssignmentStatus.INTERRUPTED -> RuntimeTheme.colorScheme.error
        BotAssignmentStatus.COMPLETED -> RuntimeTheme.colorScheme.tertiary
        BotAssignmentStatus.FAILED -> RuntimeTheme.colorScheme.error
        BotAssignmentStatus.CANCELLED -> RuntimeTheme.colorScheme.onSurfaceVariant
    }
    val detail = assignment.summary?.takeIf { it.isNotBlank() } ?: assignment.error
    val timing = if (assignment.status == BotAssignmentStatus.RUNNING) {
        stringResource(
            R.string.fbot_work_running_for,
            formatDurationClock(now - assignment.startedAt),
        )
    } else {
        assignment.finishedAt
            ?.let { stringResource(R.string.fbot_work_took, formatDurationClock(it - assignment.startedAt)) }
            .orEmpty()
    }
    Surface(
        onClick = { expanded = !expanded },
        shape = RuntimeTheme.shapes.small,
        color = RuntimeTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    assignment.botName,
                    style = RuntimeTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    color = statusColor.copy(alpha = 0.12f),
                    contentColor = statusColor,
                    shape = CircleShape,
                ) {
                    Text(
                        statusLabel(assignment.status),
                        style = RuntimeTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                if (assignment.status.isActive) {
                    RuntimeIconButton(
                        onClick = { onCancel(assignment.id) },
                        modifier = Modifier.size(32.dp),
                        contentDescription = stringResource(R.string.fbot_work_cancel),
                    ) {
                        RuntimeIcon(RuntimeIconName.Stop, Modifier.size(16.dp), tint = statusColor)
                    }
                }
            }
            if (expanded && assignment.independent) {
                RuntimeTextButton(onClick = { onContinue(assignment) }) {
                    Text(stringResource(if (assignment.status.isActive) R.string.fbot_assignment_add_instruction else R.string.fbot_assignment_continue))
                }
                Text(stringResource(R.string.fbot_assignment_round, assignment.revision), style = RuntimeTheme.typography.labelSmall)
            }
            Text(
                assignment.title,
                style = RuntimeTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (timing.isNotBlank()) {
                Text(
                    timing,
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded && !assignment.error.isNullOrBlank()) {
                Text(assignment.error.orEmpty(), style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.error)
            }
            if (expanded) TaskCapabilityGrantSummary(assignment, now)
            if (!liveText.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    RuntimeCircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.5.dp)
                    Text(
                        text = liveText,
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!expanded) {
                Text(
                    stringResource(R.string.fbot_work_tap_detail),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun liveStatusText(message: GroupMessage?, assignment: BotAssignment?): String? {
    if (message == null) {
        val task = assignment ?: return null
        return when (task.status) {
            BotAssignmentStatus.COMPLETED ->
                task.summary?.takeIf { it.isNotBlank() } ?: stringResource(R.string.fbot_work_status_completed)
            BotAssignmentStatus.FAILED ->
                task.error?.takeIf { it.isNotBlank() }
                    ?: task.summary?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.fbot_work_status_failed)
            BotAssignmentStatus.BLOCKED ->
                task.error?.takeIf { it.isNotBlank() }
                    ?: task.summary?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.fbot_assignment_blocked)
            BotAssignmentStatus.CANCELLED -> stringResource(R.string.fbot_work_status_cancelled)
            BotAssignmentStatus.INTERRUPTED -> stringResource(R.string.fbot_assignment_interrupted)
            BotAssignmentStatus.WAITING_CHILDREN -> stringResource(R.string.fbot_assignment_waiting_children)
            BotAssignmentStatus.QUEUED -> stringResource(R.string.fbot_assignment_queued)
            BotAssignmentStatus.RUNNING -> stringResource(R.string.fbot_member_waiting_start)
        }
    }
    val runningStep = message.steps.lastOrNull { it.success == null }
    if (runningStep != null) return officeStepAction(runningStep)
    outputSnippet(message.contentText.takeLast(512).toString())?.let { return it }
    reasoningSnippet(message.reasoning)?.let { return it }
    return stringResource(R.string.fbot_office_thinking_fallback)
}

@Composable
internal fun statusLabel(status: BotAssignmentStatus): String = when (status) {
    BotAssignmentStatus.WAITING_CHILDREN -> stringResource(R.string.fbot_assignment_waiting_children)
    BotAssignmentStatus.QUEUED -> stringResource(R.string.fbot_assignment_queued)
    BotAssignmentStatus.BLOCKED -> stringResource(R.string.fbot_assignment_blocked)
    BotAssignmentStatus.INTERRUPTED -> stringResource(R.string.fbot_assignment_interrupted)
    BotAssignmentStatus.RUNNING -> stringResource(R.string.fbot_work_status_running)
    BotAssignmentStatus.COMPLETED -> stringResource(R.string.fbot_work_status_completed)
    BotAssignmentStatus.FAILED -> stringResource(R.string.fbot_work_status_failed)
    BotAssignmentStatus.CANCELLED -> stringResource(R.string.fbot_work_status_cancelled)
}
