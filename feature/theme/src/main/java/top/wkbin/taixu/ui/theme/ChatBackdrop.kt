package top.wkbin.taixu.ui.theme

import top.wkbin.taixu.ui.miuix.RuntimeTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/** Scoped to the conversation; terminal, browser and settings keep their own surfaces. */
val LocalChatBackgroundActive = staticCompositionLocalOf { false }

@Composable
fun chatBackdropSurface(base: Color = RuntimeTheme.colorScheme.surfaceContainerLow): Color =
    if (LocalChatBackgroundActive.current) base.copy(alpha = 0.92f) else base

@Composable
fun chatBackdropChrome(): Color =
    if (LocalChatBackgroundActive.current) RuntimeTheme.colorScheme.surface.copy(alpha = 0.86f)
    else RuntimeTheme.colorScheme.surface

/** 轻盈克制的微悬浮阴影，零外扩泛灰，保持底栏与浮层通透干净。 */
fun Modifier.chatSoftDropShadow(shape: Shape): Modifier = dropShadow(
    shape = shape,
    shadow = Shadow(
        radius = 14.dp,
        spread = 0.dp,
        color = Color.Black,
        alpha = 0.05f,
        offset = DpOffset(0.dp, 3.dp),
    ),
)
