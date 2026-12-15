package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSearchBar
import top.wkbin.taixu.ui.components.TaiXuHaptics
import top.wkbin.taixu.ui.components.runtimeListScrollEffects

/**
 * 会话内大纲（轮次轨迹视图）：展示轮次角标、摘要、时间、工具调用次数与「仅看提问」筛选，
 * 支持关键词与 `#轮次` 过滤及点击直跳。
 */
@Composable
internal fun ChatOutlineSheet(
    messages: List<HarnessMessage>,
    onJump: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var onlyUserQuestions by rememberSaveable { mutableStateOf(false) }
    val entries = remember(messages) { projectChatOutline(messages) }
    val userCount = remember(entries) { entries.count { it.fromUser } }
    val filtered = remember(entries, query, onlyUserQuestions) {
        filterChatOutline(entries, query, onlyUserQuestions)
    }
    val timeFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    PlainBackdropModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.chat_outline_title), style = RuntimeTheme.typography.titleLarge)
            RuntimeSearchBar(
                query = query,
                onQueryChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.chat_outline_search_hint),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RuntimeFilterChip(
                    selected = !onlyUserQuestions,
                    onClick = { onlyUserQuestions = false },
                    label = { Text("全部 (${entries.size})") },
                    shape = RuntimeTheme.shapes.small,
                )
                RuntimeFilterChip(
                    selected = onlyUserQuestions,
                    onClick = { onlyUserQuestions = true },
                    label = { Text("仅看提问 ($userCount)") },
                    shape = RuntimeTheme.shapes.small,
                )
            }
            if (filtered.isEmpty()) {
                Text(
                    stringResource(R.string.chat_outline_empty),
                    style = RuntimeTheme.typography.bodyMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(Modifier.fillMaxWidth().runtimeListScrollEffects(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(filtered, key = { it.id }) { entry ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                TaiXuHaptics.tap(context)
                                onJump(entry.id)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RuntimeIcon(if (entry.fromUser) RuntimeIconName.Chat else RuntimeIconName.Bot, Modifier.width(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "#${entry.turnIndex}",
                                    style = RuntimeTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = RuntimeTheme.colorScheme.primary,
                                )
                                Text(
                                    text = entry.summary,
                                    style = RuntimeTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            val toolHint = if (entry.toolCallCount > 0) " · ${entry.toolCallCount} 次工具调用" else ""
                            Text(
                                text = timeFormat.format(Date(entry.createdAt)) + toolHint,
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
