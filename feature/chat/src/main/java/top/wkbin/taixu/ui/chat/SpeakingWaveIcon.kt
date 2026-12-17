package top.wkbin.taixu.ui.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.sin

/** 朗读中的动态声纹图标：4 根柱条循环起伏，相位 State 在 Canvas 绘制阶段读取。 */
@Composable
internal fun SpeakingWaveIcon(modifier: Modifier = Modifier, tint: Color) {
    val phase: State<Float> = rememberInfiniteTransition(label = "speaking_wave").animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    Canvas(modifier) {
        val bars = 4
        val gap = size.width * 0.14f
        val barWidth = (size.width - gap * (bars - 1)) / bars
        val centerY = size.height / 2f
        val currentPhase = phase.value
        for (index in 0 until bars) {
            val wave = (sin(currentPhase + index * 1.15f) + 1f) / 2f
            val barHeight = size.height * (0.28f + 0.72f * wave)
            drawRoundRect(
                color = tint,
                topLeft = Offset(index * (barWidth + gap), centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}
