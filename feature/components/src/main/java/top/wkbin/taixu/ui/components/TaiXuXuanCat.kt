package top.wkbin.taixu.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import top.wkbin.taixu.core.model.XuanCatMood
import top.wkbin.taixu.ui.miuix.RuntimeTheme

/**
 * 太墟·小玄猫（XuanCat）纯 Compose Canvas 矢量吉祥物：
 * - 零图片资源、零原生依赖，全程跟随 [RuntimeTheme.colorScheme] 浅色/深色与主题调色板；
 * - 支持 7 种情绪（待机眨眼 / 思索上眺 / 执行亮瞳 / 聆听声波 / 开心笑眼 / 警觉叹号 / 夜间打盹）；
 * - 支持侧边半隐探头（[dockedPeekSide] = -1 左探头 / 1 右探头 / 0 居中完整显示）。
 */
@Composable
fun TaiXuXuanCat(
    mood: XuanCatMood,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    animate: Boolean = true,
    dockedPeekSide: Int = 0,
    onClick: (() -> Unit)? = null,
) {
    val colors = RuntimeTheme.colorScheme
    // 玄墨毛色：在浅色下取近玄黑描边，在深色下稍提亮度并配微弱外轮廓，确保始终与底面分离。
    val furDark = lerp(colors.onSurface, colors.primaryContainer, 0.14f)
    val furDeep = lerp(furDark, colors.inverseSurface, 0.35f)
    val earInner = lerp(colors.primary, colors.tertiary, 0.45f).copy(alpha = 0.85f)
    val starGlow = when (mood) {
        XuanCatMood.ALERT -> colors.error
        XuanCatMood.HAPPY -> lerp(colors.tertiary, colors.primary, 0.5f)
        XuanCatMood.LISTENING -> colors.secondary
        else -> colors.primary
    }
    val scleraColor = colors.surface
    val outlineColor = colors.outline.copy(alpha = 0.45f)

    // 打盹 / 省电 / 系统移除动画时只画静态猫；动画值只在绘制阶段读取，不触发重组。
    val motion = animate && mood != XuanCatMood.SLEEPING && rememberXuanCatMotionAllowed()
    val phaseState: State<Float>
    val breatheState: State<Float>
    if (motion) {
        val transition = rememberInfiniteTransition(label = "xuancat")
        phaseState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "xuancat_phase",
        )
        breatheState = transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "xuancat_bob",
        )
    } else {
        phaseState = remember { mutableFloatStateOf(0.15f) }
        breatheState = remember { mutableFloatStateOf(0f) }
    }

    val clickMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .size(size)
            .then(clickMod)
            .semantics { contentDescription = "小玄猫 · ${mood.label}" },
    ) {
        val phase = phaseState.value
        val breathe = breatheState.value
        val w = this.size.width
        val h = this.size.height
        val unit = minOf(w, h) / 100f
        val peekShiftX = when {
            dockedPeekSide < 0 -> -18f * unit
            dockedPeekSide > 0 -> 18f * unit
            else -> 0f
        }
        val bobAmplitude = if (mood == XuanCatMood.HAPPY) 2.8f else 1.5f
        val bobY = breathe * bobAmplitude * unit

        withTransform({
            translate(left = peekShiftX, top = bobY)
        }) {
            val cx = 50f * unit
            val headCy = 57f * unit

            // 摇摆猫尾（从右后方绕出）
            drawXuanCatTail(
                unit = unit,
                phase = phase,
                mood = mood,
                furColor = furDeep,
                ringColor = starGlow,
            )

            // 颈部星环微弧
            drawArc(
                color = starGlow.copy(alpha = 0.72f),
                startAngle = 20f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = Offset(30f * unit, 72f * unit),
                size = Size(40f * unit, 16f * unit),
                style = Stroke(width = 3.2f * unit, cap = StrokeCap.Round),
            )

            // 左、右猫耳（含轻微抽动）
            val earTwitch = if (mood == XuanCatMood.LISTENING || mood == XuanCatMood.ALERT) {
                sin(phase * 4f * PI.toFloat()) * 2.5f
            } else {
                0f
            }
            drawCatEar(cx, headCy, unit, isLeft = true, furColor = furDark, innerColor = earInner, outlineColor = outlineColor, twitchDeg = earTwitch)
            drawCatEar(cx, headCy, unit, isLeft = false, furColor = furDark, innerColor = earInner, outlineColor = outlineColor, twitchDeg = -earTwitch * 0.6f)

            // 圆润猫头主体
            val headPath = Path().apply {
                moveTo(22f * unit, 52f * unit)
                cubicTo(20f * unit, 34f * unit, 35f * unit, 29f * unit, 50f * unit, 29f * unit)
                cubicTo(65f * unit, 29f * unit, 80f * unit, 34f * unit, 78f * unit, 52f * unit)
                cubicTo(81f * unit, 71f * unit, 68f * unit, 82f * unit, 50f * unit, 82f * unit)
                cubicTo(32f * unit, 82f * unit, 19f * unit, 71f * unit, 22f * unit, 52f * unit)
                close()
            }
            drawPath(path = headPath, color = furDark)
            drawPath(
                path = headPath,
                color = outlineColor,
                style = Stroke(width = 1.6f * unit, join = StrokeJoin.Round),
            )

            // 额间太墟四角星印
            val starPulse = if (mood == XuanCatMood.THINKING || mood == XuanCatMood.WORKING) {
                1f + 0.18f * sin(phase * 2f * PI.toFloat())
            } else {
                1f
            }
            drawFourPointStar(
                center = Offset(50f * unit, 40f * unit),
                outerRadius = 5.4f * unit * starPulse,
                innerRadius = 2.1f * unit * starPulse,
                color = starGlow,
            )

            // 双眼
            drawXuanCatEyes(
                unit = unit,
                mood = mood,
                phase = phase,
                scleraColor = scleraColor,
                accentColor = starGlow,
            )

            // 鼻吻 + 腮红点缀 + 胡须
            drawFourPointStar(
                center = Offset(50f * unit, 63.5f * unit),
                outerRadius = 2.1f * unit,
                innerRadius = 1.2f * unit,
                color = earInner,
            )
            val mouthY = 66f * unit
            val mouthPath = Path().apply {
                moveTo(45.5f * unit, mouthY + 1.2f * unit)
                quadraticTo(47.8f * unit, mouthY + 3.4f * unit, 50f * unit, mouthY + 0.4f * unit)
                quadraticTo(52.2f * unit, mouthY + 3.4f * unit, 54.5f * unit, mouthY + 1.2f * unit)
            }
            drawPath(
                path = mouthPath,
                color = scleraColor.copy(alpha = 0.85f),
                style = Stroke(width = 1.7f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            // 胡须（左右各两条简洁细线）
            for (dir in listOf(-1f, 1f)) {
                val baseX = (50f + dir * 21f) * unit
                val tipX = (50f + dir * 32f) * unit
                drawLine(
                    color = outlineColor.copy(alpha = 0.65f),
                    start = Offset(baseX, 60f * unit),
                    end = Offset(tipX, 58f * unit),
                    strokeWidth = 1.3f * unit,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = outlineColor.copy(alpha = 0.65f),
                    start = Offset(baseX, 64f * unit),
                    end = Offset(tipX, 65f * unit),
                    strokeWidth = 1.3f * unit,
                    cap = StrokeCap.Round,
                )
            }

            // 情绪外围微特效（声波 / 星辉 / 警觉符号 / 睡意点）
            drawMoodAuraAccents(
                unit = unit,
                mood = mood,
                phase = phase,
                accentColor = starGlow,
                softColor = earInner,
            )
        }
    }
}
