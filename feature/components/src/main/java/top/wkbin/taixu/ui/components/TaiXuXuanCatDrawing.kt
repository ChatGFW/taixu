package top.wkbin.taixu.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import top.wkbin.taixu.core.model.XuanCatMood

internal fun DrawScope.drawXuanCatTail(
    unit: Float,
    phase: Float,
    mood: XuanCatMood,
    furColor: Color,
    ringColor: Color,
) {
    val speed = if (mood == XuanCatMood.HAPPY) 4f else 2f
    val sway = sin(phase * speed * PI.toFloat()) * (if (mood == XuanCatMood.SLEEPING) 1.5f else 5.5f)
    val tailPath = Path().apply {
        moveTo(71f * unit, 74f * unit)
        cubicTo(
            84f * unit,
            (72f + sway * 0.4f) * unit,
            90f * unit,
            (56f + sway * 0.8f) * unit,
            (84f + sway * 0.6f) * unit,
            (46f - sway * 0.4f) * unit,
        )
    }
    drawPath(
        path = tailPath,
        color = furColor,
        style = Stroke(width = 6.2f * unit, cap = StrokeCap.Round),
    )
    drawCircle(
        color = ringColor.copy(alpha = 0.9f),
        radius = 2.6f * unit,
        center = Offset((84f + sway * 0.6f) * unit, (46f - sway * 0.4f) * unit),
    )
}

internal fun DrawScope.drawCatEar(
    cx: Float,
    headCy: Float,
    unit: Float,
    isLeft: Boolean,
    furColor: Color,
    innerColor: Color,
    outlineColor: Color,
    twitchDeg: Float,
) {
    val sign = if (isLeft) -1f else 1f
    val pivot = Offset(cx + sign * 18f * unit, headCy - 18f * unit)
    withTransform({ rotate(degrees = twitchDeg, pivot = pivot) }) {
        val outer = Path().apply {
            moveTo((50f + sign * 10f) * unit, 33f * unit)
            lineTo((50f + sign * 26f) * unit, 17f * unit)
            lineTo((50f + sign * 28f) * unit, 41f * unit)
            close()
        }
        val inner = Path().apply {
            moveTo((50f + sign * 14f) * unit, 32f * unit)
            lineTo((50f + sign * 24f) * unit, 22f * unit)
            lineTo((50f + sign * 25f) * unit, 37f * unit)
            close()
        }
        drawPath(outer, color = furColor)
        drawPath(outer, color = outlineColor, style = Stroke(width = 1.4f * unit, join = StrokeJoin.Round))
        drawPath(inner, color = innerColor)
    }
}

internal fun DrawScope.drawXuanCatEyes(
    unit: Float,
    mood: XuanCatMood,
    phase: Float,
    scleraColor: Color,
    accentColor: Color,
) {
    val leftX = 37.5f * unit
    val rightX = 62.5f * unit
    val eyeY = 55f * unit

    when (mood) {
        XuanCatMood.HAPPY -> {
            for (ex in listOf(leftX, rightX)) {
                val arc = Path().apply {
                    moveTo(ex - 5.2f * unit, eyeY + 1.5f * unit)
                    quadraticTo(ex, eyeY - 5.2f * unit, ex + 5.2f * unit, eyeY + 1.5f * unit)
                }
                drawPath(arc, color = scleraColor, style = Stroke(width = 2.6f * unit, cap = StrokeCap.Round))
            }
        }
        XuanCatMood.SLEEPING -> {
            for (ex in listOf(leftX, rightX)) {
                val closed = Path().apply {
                    moveTo(ex - 4.8f * unit, eyeY)
                    quadraticTo(ex, eyeY + 3.2f * unit, ex + 4.8f * unit, eyeY)
                }
                drawPath(closed, color = scleraColor.copy(alpha = 0.85f), style = Stroke(width = 2.2f * unit, cap = StrokeCap.Round))
            }
        }
        else -> {
            val blinking = mood == XuanCatMood.IDLE && (phase in 0.88f..0.94f)
            if (blinking) {
                for (ex in listOf(leftX, rightX)) {
                    drawLine(
                        color = scleraColor,
                        start = Offset(ex - 4.8f * unit, eyeY),
                        end = Offset(ex + 4.8f * unit, eyeY),
                        strokeWidth = 2.2f * unit,
                        cap = StrokeCap.Round,
                    )
                }
            } else {
                val radiusY = when (mood) {
                    XuanCatMood.THINKING -> 3.8f * unit
                    XuanCatMood.ALERT -> 6.0f * unit
                    else -> 5.1f * unit
                }
                val glanceX = when (mood) {
                    XuanCatMood.THINKING -> cos(phase * 2f * PI.toFloat()) * 1.4f * unit
                    else -> 0f
                }
                val glanceY = if (mood == XuanCatMood.THINKING) -1.2f * unit else 0f
                for (ex in listOf(leftX, rightX)) {
                    drawOval(
                        color = scleraColor,
                        topLeft = Offset(ex - 4.6f * unit, eyeY - radiusY),
                        size = Size(9.2f * unit, radiusY * 2f),
                    )
                    drawCircle(
                        color = accentColor,
                        radius = 2.3f * unit,
                        center = Offset(ex + glanceX, eyeY + glanceY),
                    )
                    drawCircle(
                        color = scleraColor,
                        radius = 0.95f * unit,
                        center = Offset(ex + glanceX - 1.1f * unit, eyeY + glanceY - 1.1f * unit),
                    )
                }
            }
        }
    }
}

internal fun DrawScope.drawMoodAuraAccents(
    unit: Float,
    mood: XuanCatMood,
    phase: Float,
    accentColor: Color,
    softColor: Color,
) {
    when (mood) {
        XuanCatMood.LISTENING -> {
            val waveAlpha = 0.45f + 0.45f * sin(phase * 4f * PI.toFloat())
            drawArc(
                color = accentColor.copy(alpha = waveAlpha),
                startAngle = -40f,
                sweepAngle = 80f,
                useCenter = false,
                topLeft = Offset(72f * unit, 26f * unit),
                size = Size(16f * unit, 22f * unit),
                style = Stroke(width = 2.1f * unit, cap = StrokeCap.Round),
            )
            drawArc(
                color = accentColor.copy(alpha = waveAlpha * 0.65f),
                startAngle = -40f,
                sweepAngle = 80f,
                useCenter = false,
                topLeft = Offset(76f * unit, 21f * unit),
                size = Size(20f * unit, 32f * unit),
                style = Stroke(width = 1.8f * unit, cap = StrokeCap.Round),
            )
        }
        XuanCatMood.HAPPY, XuanCatMood.WORKING -> {
            val sparkleAlpha = 0.55f + 0.45f * sin(phase * 2f * PI.toFloat())
            drawFourPointStar(
                center = Offset(17f * unit, 30f * unit),
                outerRadius = 4.0f * unit,
                innerRadius = 1.5f * unit,
                color = accentColor.copy(alpha = sparkleAlpha),
            )
            drawFourPointStar(
                center = Offset(82f * unit, 24f * unit),
                outerRadius = 3.2f * unit,
                innerRadius = 1.2f * unit,
                color = softColor.copy(alpha = sparkleAlpha),
            )
        }
        XuanCatMood.ALERT -> {
            drawCircle(color = accentColor, radius = 2.2f * unit, center = Offset(81f * unit, 22f * unit))
            drawLine(
                color = accentColor,
                start = Offset(81f * unit, 10f * unit),
                end = Offset(81f * unit, 17f * unit),
                strokeWidth = 2.8f * unit,
                cap = StrokeCap.Round,
            )
        }
        XuanCatMood.SLEEPING -> {
            val drift = phase * 5f * unit
            drawCircle(color = accentColor.copy(alpha = 0.55f), radius = 1.8f * unit, center = Offset(76f * unit, 27f * unit - drift * 0.4f))
            drawCircle(color = accentColor.copy(alpha = 0.35f), radius = 2.6f * unit, center = Offset(82f * unit, 20f * unit - drift * 0.6f))
        }
        else -> Unit
    }
}

internal fun DrawScope.drawFourPointStar(
    center: Offset,
    outerRadius: Float,
    innerRadius: Float,
    color: Color,
) {
    val path = Path().apply {
        for (i in 0 until 8) {
            val r = if (i % 2 == 0) outerRadius else innerRadius
            val angle = (i * 45.0 - 90.0) * PI / 180.0
            val x = center.x + (r * cos(angle)).toFloat()
            val y = center.y + (r * sin(angle)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    drawPath(path = path, color = color)
}
