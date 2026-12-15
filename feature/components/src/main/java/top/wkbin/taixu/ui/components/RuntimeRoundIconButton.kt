package top.wkbin.taixu.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.glass.GlassIconButton

/**
 * 设计系统统一圆形图标按钮：顶栏、弹层、图片预览的返回/关闭/保存都用它。
 *
 * 底层就是 miuix 的 `GlassIconButton`（顶栏与 Sheet 也在用同一套），
 * 颜色一律取 [RuntimeTheme]：亮色 `surfaceContainerHigh` 偏白、暗色偏黑，自动跟随主题。
 */
@Composable
fun RuntimeRoundIconButton(
    icon: RuntimeIconName,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    fill: Color = RuntimeTheme.colorScheme.surfaceContainerHigh,
    iconTint: Color = RuntimeTheme.colorScheme.onSurface,
) {
    GlassIconButton(
        onClick = onClick,
        modifier = modifier.semantics { this.contentDescription = contentDescription },
        size = size,
        fill = fill,
    ) {
        RuntimeIcon(icon, Modifier.size(size * 0.5f), iconTint)
    }
}

/**
 * 同上，但内容自绘（例如保存中显示进度圈）。样式、尺寸、语义保持一致。
 */
@Composable
fun RuntimeRoundIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    fill: Color = RuntimeTheme.colorScheme.surfaceContainerHigh,
    content: @Composable () -> Unit,
) {
    GlassIconButton(
        onClick = onClick,
        modifier = modifier.semantics { this.contentDescription = contentDescription },
        size = size,
        fill = fill,
        content = content,
    )
}
