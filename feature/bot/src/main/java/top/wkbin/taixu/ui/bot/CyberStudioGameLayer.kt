package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class CyberGamePopup(
    val id: Long,
    val roomX: Float,
    val roomY: Float,
    val text: String,
    val color: Color,
    val createdAtMs: Long,
)

/** 游戏化交互层：RTS 选中光圈、自主巡逻赛博无人机、飘字反馈特效。 */
@Composable
internal fun CyberStudioGameLayer(
    actors: List<OfficeActor>,
    selectedId: String?,
    palette: CyberStudioPalette,
    popups: List<CyberGamePopup>,
    radarPulseAtMs: Long = 0L,
    celebrationBurstAtMs: Long = 0L,
    celebrationOrigin: Offset = Offset(96f, 180f),
    nowMs: Long,
    originX: Float,
    originY: Float,
    scale: Float,
    motionEnabled: Boolean,
    onTapDrone: (roomX: Float, roomY: Float) -> Unit,
    onTapBeacon: (roomX: Float, roomY: Float) -> Unit = { _, _ -> },
    onTapBlimp: (roomX: Float, roomY: Float) -> Unit = { _, _ -> },
    onTapArcade: (roomX: Float, roomY: Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val dronePos = remember(nowMs, motionEnabled) {
        if (!motionEnabled || nowMs <= 0L) {
            Offset(144f, PixelOfficeScene.y(196f))
        } else {
            val t = (nowMs / 1000.0) * 0.45
            val x = 96f + 64f * sin(t).toFloat()
            val y = PixelOfficeScene.y(200f) + 68f * sin(t * 0.7).toFloat()
            Offset(x, y)
        }
    }
    val blimpPos = remember(nowMs, motionEnabled) {
        if (!motionEnabled || nowMs <= 0L) {
            Offset(44f, -34f)
        } else {
            val cycle = ((nowMs / 1000.0) * 14.0) % 260.0
            Offset((cycle - 34.0).toFloat(), -34f + 4f * sin(nowMs / 900.0).toFloat())
        }
    }

    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            // 1. 选中角色的 RTS 游戏光圈
            val selectedActor = actors.firstOrNull { it.botId == selectedId }
            if (selectedActor != null) {
                val cx = originX + selectedActor.x * scale
                val cy = originY + (selectedActor.y + 1.5f) * scale
                val pulse = if (motionEnabled) (sin(nowMs / 240.0).toFloat() + 1f) * 0.5f else 0.5f
                val rx = (11f + 1.8f * pulse) * scale
                val ry = (4.2f + 0.7f * pulse) * scale
                drawOval(
                    color = palette.accentPrimary.copy(alpha = 0.25f),
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2f, ry * 2f),
                )
                drawOval(
                    color = palette.accentPrimary,
                    topLeft = Offset(cx - rx, cy - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(
                        width = (1.1f * scale).coerceAtLeast(1.5f),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(3f * scale, 2f * scale),
                            phase = if (motionEnabled) ((nowMs / 30L) % 100).toFloat() else 0f,
                        ),
                    ),
                )
            }

            // 2. 巡逻赛博小无人机 + 扫描忙碌成员光束
            val dx = originX + dronePos.x * scale
            val dy = originY + dronePos.y * scale
            val bob = if (motionEnabled) sin(nowMs / 220.0).toFloat() * 1.4f * scale else 0f
            val busyNearby = actors.firstOrNull {
                (it.state == BotAvatarState.EXECUTING || it.state == BotAvatarState.THINKING) &&
                    kotlin.math.hypot((it.x - dronePos.x).toDouble(), (it.y - dronePos.y).toDouble()) < 48.0
            }
            if (busyNearby != null) {
                val bx = originX + busyNearby.x * scale
                val by = originY + (busyNearby.y - 8f) * scale
                drawLine(
                    color = palette.accentSuccess.copy(alpha = 0.45f),
                    start = Offset(dx, dy + bob + 2f * scale),
                    end = Offset(bx, by),
                    strokeWidth = (1.1f * scale).coerceAtLeast(1.5f),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.5f * scale, 2f * scale)),
                )
            }
            // 无人机阴影、双旋翼光环与传感器核心
            drawOval(
                color = Color.Black.copy(alpha = 0.16f),
                topLeft = Offset(dx - 4f * scale, dy + 7f * scale),
                size = Size(8f * scale, 2.5f * scale),
            )
            // 左右旋翼
            val rotorAlpha = if (motionEnabled) 0.4f + 0.35f * sin(nowMs / 70.0).toFloat() else 0.5f
            drawOval(
                color = palette.accentPrimary.copy(alpha = rotorAlpha),
                topLeft = Offset(dx - 6.8f * scale, dy + bob - 3.8f * scale),
                size = Size(4.2f * scale, 1.5f * scale),
            )
            drawOval(
                color = palette.accentPrimary.copy(alpha = rotorAlpha),
                topLeft = Offset(dx + 2.6f * scale, dy + bob - 3.8f * scale),
                size = Size(4.2f * scale, 1.5f * scale),
            )
            drawCircle(
                color = palette.accentPrimary.copy(alpha = 0.22f),
                radius = 5.5f * scale,
                center = Offset(dx, dy + bob),
            )
            drawRoundRect(
                color = if (palette.isLight) Color(0xFF1E3A5F) else Color(0xFF0F172A),
                topLeft = Offset(dx - 3.8f * scale, dy + bob - 2.2f * scale),
                size = Size(7.6f * scale, 4.4f * scale),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f * scale, 2f * scale),
            )
            drawCircle(
                color = palette.accentPrimary,
                radius = 1.3f * scale,
                center = Offset(dx, dy + bob),
            )

            // 3. 信号塔全屏扫描雷达波纹彩蛋
            val radarAge = if (radarPulseAtMs > 0L && nowMs >= radarPulseAtMs) nowMs - radarPulseAtMs else Long.MAX_VALUE
            if (radarAge in 0L..1600L) {
                val p = radarAge / 1600f
                val rx = originX + 96f * scale
                val ry = originY - 21f * scale
                val rad = (12f + p * 260f) * scale
                drawCircle(
                    color = palette.accentPrimary.copy(alpha = (1f - p) * 0.55f),
                    radius = rad,
                    center = Offset(rx, ry),
                    style = Stroke(width = (1.6f * scale).coerceAtLeast(2f)),
                )
            }

            // 4. 空中巡航霓虹飞艇彩蛋（尾翼 + 吊舱 + 航标灯）
            val bx = originX + blimpPos.x * scale
            val by = originY + blimpPos.y * scale
            // 尾翼
            drawRect(
                color = palette.accentSecondary.copy(alpha = 0.8f),
                topLeft = Offset(bx - 13.5f * scale, by - 7.5f * scale),
                size = Size(4f * scale, 3.5f * scale),
            )
            // 主气囊
            drawOval(
                color = palette.furnitureBody,
                topLeft = Offset(bx - 13f * scale, by - 5.2f * scale),
                size = Size(26f * scale, 10.4f * scale),
            )
            drawOval(
                color = palette.accentSecondary.copy(alpha = 0.85f),
                topLeft = Offset(bx - 13f * scale, by - 5.2f * scale),
                size = Size(26f * scale, 10.4f * scale),
                style = Stroke(width = (0.9f * scale).coerceAtLeast(1.2f)),
            )
            // 下挂吊舱与发光条
            drawRoundRect(
                color = palette.screenBg,
                topLeft = Offset(bx - 5.5f * scale, by + 4.5f * scale),
                size = Size(11f * scale, 3f * scale),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.2f * scale, 1.2f * scale),
            )
            drawRect(
                color = palette.accentPrimary,
                topLeft = Offset(bx - 6f * scale, by - 0.8f * scale),
                size = Size(12f * scale, 1.6f * scale),
            )

            // 5. 任务完成烟花彩带特效
            val burstAge = if (celebrationBurstAtMs > 0L && nowMs >= celebrationBurstAtMs) nowMs - celebrationBurstAtMs else Long.MAX_VALUE
            if (burstAge in 0L..1800L) {
                val p = burstAge / 1800f
                val ox = originX + celebrationOrigin.x * scale
                val oy = originY + celebrationOrigin.y * scale
                val colors = listOf(palette.accentPrimary, palette.accentSecondary, palette.accentWarm, palette.accentSuccess)
                for (i in 0 until 14) {
                    val angle = (i * (2.0 * PI / 14.0)) + 0.25
                    val dist = (6f + p * 34f) * scale
                    val px = ox + cos(angle).toFloat() * dist
                    val py = oy + sin(angle).toFloat() * dist + p * p * 14f * scale
                    drawCircle(
                        color = colors[i % colors.size].copy(alpha = (1f - p).coerceIn(0f, 1f)),
                        radius = (1.6f * scale * (1f - p * 0.4f)).coerceAtLeast(1.4f),
                        center = Offset(px, py),
                    )
                }
            }
        }

        // 彩蛋点击热区：信号塔、飞艇、隐藏街机
        val eggSize = 36.dp
        val halfEggPx = with(density) { (eggSize / 2).roundToPx() }
        Box(
            modifier = Modifier
                .offset { IntOffset((originX + 96f * scale).roundToInt() - halfEggPx, (originY - 16f * scale).roundToInt() - halfEggPx) }
                .size(eggSize)
                .testTag("cyber-tower-beacon")
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onTapBeacon(96f, -16f)
                },
        )
        Box(
            modifier = Modifier
                .offset { IntOffset((originX + blimpPos.x * scale).roundToInt() - halfEggPx, (originY + blimpPos.y * scale).roundToInt() - halfEggPx) }
                .size(eggSize)
                .testTag("cyber-sky-blimp")
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onTapBlimp(blimpPos.x, blimpPos.y)
                },
        )
        val arcadeY = PixelOfficeScene.y(366f)
        Box(
            modifier = Modifier
                .offset { IntOffset((originX + 155f * scale).roundToInt() - halfEggPx, (originY + arcadeY * scale).roundToInt() - halfEggPx) }
                .size(eggSize)
                .testTag("cyber-arcade-egg")
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onTapArcade(155f, arcadeY)
                },
        )

        // 无人机点击热区
        val tapSize = 36.dp
        Box(
            modifier = Modifier
                .offset {
                    val px = (originX + dronePos.x * scale).roundToInt()
                    val py = (originY + dronePos.y * scale).roundToInt()
                    IntOffset(px - with(density) { (tapSize / 2).roundToPx() }, py - with(density) { (tapSize / 2).roundToPx() })
                }
                .size(tapSize)
                .testTag("cyber-patrol-drone")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onTapDrone(dronePos.x, dronePos.y) },
        )

        // 3. 飘字特效（+XP / +能量 / 心情）
        popups.forEach { popup ->
            val ageMs = if (nowMs > 0L) (nowMs - popup.createdAtMs).coerceAtLeast(0L) else 0L
            val progress = (ageMs / 1500f).coerceIn(0f, 1f)
            val rise = progress * 16f
            val alpha = (1f - progress * progress).coerceIn(0f, 1f)
            Text(
                text = popup.text,
                style = RuntimeTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = popup.color.copy(alpha = alpha),
                modifier = Modifier.offset {
                    IntOffset(
                        (originX + (popup.roomX - 10f) * scale).roundToInt(),
                        (originY + (popup.roomY - 18f - rise) * scale).roundToInt(),
                    )
                },
            )
        }
    }
}
