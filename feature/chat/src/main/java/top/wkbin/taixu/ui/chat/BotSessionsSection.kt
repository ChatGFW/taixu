package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.model.SessionRunState
import top.wkbin.taixu.core.model.bot.BotSessionGroupRef
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.RuntimeExpandChevron
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.theme.semanticColors

private const val UNGROUPED_KEY = "__ungrouped__"

private data class BotSessionBucket(
    val key: String,
    val name: String?,
    val sessions: List<HarnessSessionEntity>,
    val busy: Boolean,
)

/** Bot 会话按群聊与私聊分桶展示：群聊按群名折叠，私聊归入独立私聊桶默认可见。 */
@Composable
internal fun BotSessionsSection(
    botSessions: List<HarnessSessionEntity>,
    groupRefs: Map<String, BotSessionGroupRef>,
    currentSessionId: String,
    sessionRunStates: Map<String, SessionRunState>,
    searchActive: Boolean,
    onSwitch: (String) -> Unit,
    onRename: (String) -> Unit,
    onDelete: (String) -> Unit,
    onHide: (String, Boolean) -> Unit,
) {
    val buckets = remember(botSessions, groupRefs, sessionRunStates) {
        botSessions.groupBy { groupRefs[it.id]?.groupId }
            .map { (groupId, sessions) ->
                val ordered = sessions.sortedWith(
                    compareByDescending<HarnessSessionEntity> { sessionRunStates[it.id].isBusy() }
                        .thenByDescending { it.updatedAt },
                )
                BotSessionBucket(
                    key = groupId ?: UNGROUPED_KEY,
                    name = groupId?.let { id -> sessions.firstNotNullOfOrNull { groupRefs[it.id]?.groupName } },
                    sessions = ordered,
                    busy = ordered.any { sessionRunStates[it.id].isBusy() },
                )
            }
            .sortedWith(
                compareBy<BotSessionBucket> { it.name == null }
                    .thenByDescending { it.sessions.first().updatedAt },
            )
    }
    var expanded by rememberSaveable {
        mutableStateOf(botSessions.any { it.id == currentSessionId })
    }
    var expandedBuckets by rememberSaveable {
        mutableStateOf(
            buckets.filter { bucket -> bucket.sessions.any { it.id == currentSessionId } }
                .map { it.key }
                .toList(),
        )
    }
    // 搜索期间强制展开，保证命中的会话一眼可见。
    val isExpanded = expanded || searchActive
    val busyCount = remember(buckets) { buckets.count { it.busy } }
    LaunchedEffect(currentSessionId) {
        val activeBucket = buckets.firstOrNull { bucket -> bucket.sessions.any { it.id == currentSessionId } }
        if (activeBucket != null && activeBucket.key !in expandedBuckets) {
            expandedBuckets = expandedBuckets + activeBucket.key
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SessionSectionHeader(
            title = stringResource(R.string.chat_drawer_bot_sessions),
            count = botSessions.size,
            expanded = isExpanded,
            onToggle = { expanded = !expanded },
            alert = busyCount > 0,
        )
        if (isExpanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                buckets.forEach { bucket ->
                    val bucketExpanded = searchActive || bucket.key in expandedBuckets
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleSurface(androidx.compose.ui.graphics.Color.Transparent, 10.dp)
                            .clickable {
                                expandedBuckets = if (bucket.key in expandedBuckets) {
                                    expandedBuckets - bucket.key
                                } else {
                                    expandedBuckets + bucket.key
                                }
                            }
                            .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        RuntimeIcon(
                            RuntimeIconName.Chat,
                            Modifier.size(16.dp),
                            RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = bucket.name ?: stringResource(R.string.chat_drawer_bot_sessions_other),
                            style = RuntimeTheme.typography.labelMedium,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (bucket.busy) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(semanticColors().warning))
                        }
                        Text(
                            text = "${bucket.sessions.size}",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.outline,
                        )
                        RuntimeExpandChevron(
                            expanded = bucketExpanded,
                            modifier = Modifier.size(14.dp),
                            tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (bucketExpanded) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            bucket.sessions.forEach { session ->
                                SessionDrawerItem(
                                    session = session,
                                    isCurrent = session.id == currentSessionId,
                                    runState = sessionRunStates[session.id] ?: SessionRunState.IDLE,
                                    onSwitch = { onSwitch(session.id) },
                                    onRename = { onRename(session.id) },
                                    onDelete = { onDelete(session.id) },
                                    onHide = { onHide(session.id, true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun SessionRunState?.isBusy(): Boolean =
    this == SessionRunState.RUNNING || this == SessionRunState.WAITING_APPROVAL || this == SessionRunState.FAILED
