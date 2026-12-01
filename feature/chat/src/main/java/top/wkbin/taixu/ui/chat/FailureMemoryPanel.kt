package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.operation.FailureMemoryAccess
import top.wkbin.taixu.harness.operation.FailureMemoryKind
import top.wkbin.taixu.harness.operation.FailureMemoryState
import top.wkbin.taixu.ui.components.RuntimeTextButton
import java.text.DateFormat
import java.util.Date

@Composable
internal fun FailureMemoryPanel(sessionId: String, access: FailureMemoryAccess) {
    var error by remember(sessionId) { mutableStateOf(false) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    val recordsFlow = remember(sessionId, access) {
        access.observe(sessionId).flowOn(Dispatchers.IO).catch { error = true; emit(null) }
    }
    val state by recordsFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val delete: (FailureMemoryState) -> Unit = { reviewed ->
        scope.launch {
            busy = true
            error = false
            try {
                withContext(Dispatchers.IO) { access.delete(sessionId, reviewed) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.chat_failure_memory_title, state?.records?.size ?: 0),
                style = RuntimeTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (!state?.records.isNullOrEmpty()) {
                RuntimeTextButton(onClick = { state?.let(delete) }, enabled = !busy) {
                    Text(
                        stringResource(R.string.chat_confirm_clear),
                        color = RuntimeTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(stringResource(R.string.chat_failure_memory_hint), style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant)
        if (error) Text(stringResource(R.string.chat_failure_memory_error), color = RuntimeTheme.colorScheme.error,
            style = RuntimeTheme.typography.bodySmall)
        if (state?.records.isNullOrEmpty() && !error) {
            Text(stringResource(R.string.chat_failure_memory_empty), style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant)
        }
        state?.let { reviewed ->
            reviewed.records.asReversed().forEach { record ->
                Surface(color = RuntimeTheme.colorScheme.surfaceContainerLow, shape = RuntimeTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(record.toolName, style = RuntimeTheme.typography.labelLarge, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            RuntimeTextButton(onClick = { delete(reviewed.copy(records = listOf(record))) }, enabled = !busy) {
                                Text(
                                    stringResource(R.string.chat_confirm_delete),
                                    color = RuntimeTheme.colorScheme.error,
                                    maxLines = 1,
                                )
                            }
                        }
                        val kind = when (record.kind) {
                            FailureMemoryKind.EXECUTION_FAILED -> R.string.chat_failure_memory_execution
                            FailureMemoryKind.POLICY_BLOCKED -> R.string.chat_failure_memory_policy
                            FailureMemoryKind.READ_INTERRUPTED -> R.string.chat_failure_memory_interrupted
                            FailureMemoryKind.OUTCOME_UNKNOWN -> R.string.chat_failure_memory_unknown
                        }
                        Text(stringResource(R.string.chat_failure_memory_details, stringResource(kind), record.attempts,
                            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(record.expiresAt))),
                            style = RuntimeTheme.typography.bodySmall)
                        SelectionContainer {
                            Text(stringResource(R.string.chat_failure_memory_source, record.signature, record.callEntryId, record.resultEntryId),
                                style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
