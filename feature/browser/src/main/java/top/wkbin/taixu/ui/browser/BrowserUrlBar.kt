package top.wkbin.taixu.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

/**
 * 底部紧凑 URL 栏：后退/（按需前进）/刷新 + 超椭圆输入胶囊 + 主色跳转圆钮。
 */
@Composable
internal fun BrowserUrlBar(
    urlInput: String,
    onUrlChange: (String) -> Unit,
    onNavigate: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onRefresh: () -> Unit,
    canGoBack: Boolean,
    canGoForward: Boolean,
) {
    var input by remember(urlInput) { mutableStateOf(urlInput) }
    Surface(
        color = RuntimeTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RuntimeIconButton(onClick = onBack, enabled = canGoBack, contentDescription = "后退") {
                RuntimeIcon(RuntimeIconName.Back, Modifier.size(17.dp))
            }
            if (canGoForward) {
                RuntimeIconButton(onClick = onForward, enabled = true, contentDescription = "前进") {
                    RuntimeIcon(RuntimeIconName.ChevronRight, Modifier.size(17.dp))
                }
            }
            RuntimeIconButton(onClick = onRefresh, contentDescription = "刷新") {
                RuntimeIcon(RuntimeIconName.Refresh, Modifier.size(17.dp))
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .squircleBackground(RuntimeTheme.colorScheme.surfaceContainerHigh, 12.dp)
                    .padding(start = 12.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        onUrlChange(it)
                    },
                    singleLine = true,
                    textStyle = RuntimeTheme.typography.bodySmall.copy(
                        color = RuntimeTheme.colorScheme.onSurface,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onNavigate() }),
                    cursorBrush = SolidColor(RuntimeTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (input.isEmpty()) {
                                Text(
                                    "https://…",
                                    style = RuntimeTheme.typography.bodySmall,
                                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                Surface(
                    onClick = onNavigate,
                    shape = CircleShape,
                    color = RuntimeTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        RuntimeIcon(
                            RuntimeIconName.ArrowUp,
                            Modifier.size(15.dp),
                            tint = RuntimeTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
    }
}
