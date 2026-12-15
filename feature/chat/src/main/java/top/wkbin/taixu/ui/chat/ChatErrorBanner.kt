package top.wkbin.taixu.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.wkbin.taixu.ui.miuix.TextButton
import top.yukonga.miuix.kmp.basic.Text

/** 聊天面板底部的错误条：支持展开完整原始错误与一键复制（从 ChatPaneContent 抽出以控制文件尺寸）。 */
@Composable
internal fun ChatErrorBanner(
    error: String,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    var expanded by remember(error) { mutableStateOf(false) }
    var copied by remember(error) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RuntimeTheme.shapes.small,
        color = RuntimeTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = error,
                    color = RuntimeTheme.colorScheme.onErrorContainer,
                    style = RuntimeTheme.typography.bodySmall,
                    maxLines = if (expanded) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(
                        text = if (expanded) "收起" else "详情",
                        color = RuntimeTheme.colorScheme.onErrorContainer,
                    )
                }
                TextButton(onClick = onClear) {
                    Text(
                        text = stringResource(R.string.chat_close),
                        color = RuntimeTheme.colorScheme.onErrorContainer,
                    )
                }
            }
            if (expanded) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp),
                    shape = RuntimeTheme.shapes.extraSmall,
                    color = RuntimeTheme.colorScheme.surface.copy(alpha = 0.45f),
                ) {
                    SelectionContainer(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                    ) {
                        Text(
                            text = error,
                            color = RuntimeTheme.colorScheme.onErrorContainer,
                            style = RuntimeTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("taixu_chat_error", error))
                            copied = true
                        },
                    ) {
                        Text(
                            text = if (copied) "已复制" else "复制错误",
                            color = RuntimeTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }
}
