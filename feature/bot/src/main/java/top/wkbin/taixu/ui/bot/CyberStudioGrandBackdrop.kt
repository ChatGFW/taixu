package top.wkbin.taixu.ui.bot

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.sin

/**
 * 宏大外景：赛博都市视差天际线、轨道星环、空中悬浮车流与基地反重力推进器。
 * 绘制在房间主体外围，随镜头平移产生视差纵深感。
 */
internal fun DrawScope.drawGrandCyberBackdrop(
    palette: CyberStudioPalette,
    nowMs: Long,
    originX: Float,
    originY: Float,
    scale: Float,
    motionEnabled: Boolean,
) {
    val w = size.width
    val h = size.height
    val t = if (motionEnabled && nowMs > 0L) nowMs / 1000f else 0f
    val pulse = (sin(t * 1.4f) + 1f) * 0.5f

    // 1. 远景轨道星环与极光弧线（视差 0.18x）
    val pFarX = originX * 0.18f
    val pFarY = originY * 0.18f
    drawCircle(
        brush = Brush.radialGradient(
            listOf(palette.accentSecondary.copy(alpha = 0.14f), Color.Transparent),
            center = Offset(w * 0.72f + pFarX * 0.3f, h * 0.14f + pFarY * 0.3f),
            radius = w * 0.55f,
        ),
        radius = w * 0.55f,
        center = Offset(w * 0.72f + pFarX * 0.3f, h * 0.14f + pFarY * 0.3f),
    )
    drawOval(
        color = palette.accentPrimary.copy(alpha = 0.16f + 0.08f * pulse),
        topLeft = Offset(-w * 0.15f + pFarX * 0.4f, h * 0.06f + pFarY * 0.4f),
        size = Size(w * 1.3f, h * 0.22f),
        style = Stroke(width = 1.6f),
    )

    // 2. 远景赛博摩天楼群（视差 0.32x）
    val pCityX = originX * 0.32f
    val horizonY = h * 0.78f + originY * 0.12f
    val farTowers = listOf(
        0.04f to 0.28f, 0.12f to 0.38f, 0.21f to 0.24f, 0.31f to 0.42f,
        0.43f to 0.31f, 0.56f to 0.46f, 0.68f to 0.34f, 0.79f to 0.44f, 0.90f to 0.30f,
    )
    farTowers.forEachIndexed { idx, (rx, rh) ->
        val bx = w * rx + (pCityX % (w * 0.15f))
        val bw = w * 0.075f
        val bh = h * rh
        val top = horizonY - bh
        drawRect(
            color = palette.cityFar.copy(alpha = 0.42f),
            topLeft = Offset(bx, top),
            size = Size(bw, bh + h * 0.3f),
        )
        // 楼顶航标灯
        drawCircle(
            color = if (idx % 2 == 0) palette.accentPrimary.copy(alpha = 0.55f + 0.4f * pulse)
            else palette.accentSecondary.copy(alpha = 0.5f),
            radius = 2.2f,
            center = Offset(bx + bw * 0.5f, top - 3f),
        )
        // 建筑霓虹竖条
        drawLine(
            color = palette.accentPrimary.copy(alpha = 0.22f),
            start = Offset(bx + bw * 0.2f, top + 8f),
            end = Offset(bx + bw * 0.2f, horizonY),
            strokeWidth = 1.2f,
        )
    }

    // 3. 空中穿梭悬浮车流光轨
    val lanes = listOf(0.22f to 1f, 0.36f to -1f, 0.58f to 1f)
    lanes.forEachIndexed { idx, (ry, dir) ->
        val ly = h * ry
        drawLine(
            color = palette.gridLine.copy(alpha = 0.22f),
            start = Offset(0f, ly),
            end = Offset(w, ly),
            strokeWidth = 0.8f,
        )
        for (car in 0..2) {
            val speed = 0.14f + idx * 0.05f
            val raw = ((t * speed + car * 0.33f) % 1.2f) - 0.1f
            val cx = if (dir > 0) raw * w else (1f - raw) * w
            val trailColor = if (dir > 0) palette.accentPrimary else palette.accentSecondary
            drawLine(
                brush = Brush.horizontalGradient(
                    if (dir > 0) listOf(Color.Transparent, trailColor.copy(alpha = 0.7f))
                    else listOf(trailColor.copy(alpha = 0.7f), Color.Transparent),
                    startX = cx - 26f,
                    endX = cx + 26f,
                ),
                start = Offset(cx - 26f, ly),
                end = Offset(cx + 26f, ly),
                strokeWidth = 2.4f,
            )
            drawCircle(Color.White.copy(alpha = 0.85f), radius = 1.8f, center = Offset(cx + dir * 24f, ly))
        }
    }

    // 3.5 漂浮赛博数据微粒（营造空间呼吸感）
    for (m in 0..9) {
        val mx = ((m * 0.113f + 0.05f) % 1f) * w + sin(t * 0.6f + m).toFloat() * 12f
        val my = (1f - ((t * (0.03f + (m % 3) * 0.01f) + m * 0.17f) % 1f)) * h
        drawCircle(
            color = (if (m % 2 == 0) palette.accentPrimary else palette.accentSecondary).copy(alpha = 0.22f + 0.14f * pulse),
            radius = 1.8f + (m % 3) * 0.6f,
            center = Offset(mx, my),
        )
    }

    // 4. 基地大厦外围结构：顶部信号塔 & 底部反重力等离子推进器
    val roomW = PixelOfficeRoom.WIDTH.toFloat()
    val roomH = PixelOfficeScene.HEIGHT.toFloat()
    withTransform({
        translate(left = originX, top = originY)
        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
    }) {
        // 顶部全息信号发射塔（x=96, y=-22..0）
        val spirePath = Path().apply {
            moveTo(84f, 0f)
            lineTo(96f, -20f)
            lineTo(108f, 0f)
            close()
        }
        drawPath(spirePath, palette.furnitureBody)
        drawPath(spirePath, palette.accentPrimary.copy(alpha = 0.75f), style = Stroke(width = 0.8f))
        drawCircle(
            color = palette.accentPrimary.copy(alpha = 0.35f + 0.4f * pulse),
            radius = 5.5f,
            center = Offset(96f, -21f),
        )
        drawCircle(palette.accentPrimary, radius = 2.2f, center = Offset(96f, -21f))

        // 底部反重力悬浮推进器（3 组离子尾焰）
        val thrusters = listOf(36f, 96f, 156f)
        thrusters.forEach { tx ->
            drawRoundRect(
                color = palette.furnitureBody,
                topLeft = Offset(tx - 12f, roomH - 1f),
                size = Size(24f, 6f),
                cornerRadius = CornerRadius(2f, 2f),
            )
            val flameH = 14f + 5f * pulse
            drawOval(
                brush = Brush.verticalGradient(
                    listOf(palette.accentPrimary.copy(alpha = 0.75f), Color.Transparent),
                    startY = roomH + 4f,
                    endY = roomH + 4f + flameH,
                ),
                topLeft = Offset(tx - 8f, roomH + 4f),
                size = Size(16f, flameH),
            )
        }
        // 大厦外框发光轮廓
        drawRoundRect(
            color = palette.accentPrimary.copy(alpha = 0.45f),
            topLeft = Offset(0f, 0f),
            size = Size(roomW, roomH),
            cornerRadius = CornerRadius(5f, 5f),
            style = Stroke(width = 1.0f),
        )
    }
}

internal fun DrawScope.drawCyberArcadeCabinet(palette: CyberStudioPalette, active: Boolean) {
    val ay = PixelOfficeScene.y(356f)
    drawRoundRect(
        color = palette.furnitureBody,
        topLeft = Offset(148f, ay),
        size = Size(14f, 20f),
        cornerRadius = CornerRadius(2f, 2f),
    )
    drawRoundRect(
        color = if (active) palette.accentWarm else palette.accentSecondary.copy(alpha = 0.7f),
        topLeft = Offset(148f, ay),
        size = Size(14f, 20f),
        cornerRadius = CornerRadius(2f, 2f),
        style = Stroke(width = 0.7f),
    )
    drawRect(color = palette.screenBg, topLeft = Offset(150.5f, ay + 2.5f), size = Size(9f, 7f))
    drawRect(
        color = (if (active) palette.accentWarm else palette.accentPrimary).copy(alpha = 0.85f),
        topLeft = Offset(151.5f, ay + 4f),
        size = Size(4f, 2f),
    )
    drawCircle(palette.accentWarm, radius = 0.9f, center = Offset(153f, ay + 12.5f))
    drawCircle(palette.accentPrimary, radius = 0.9f, center = Offset(157f, ay + 12.5f))
}

internal fun DrawScope.drawCyberDeskProps(
    dx: Float,
    dy: Float,
    palette: CyberStudioPalette,
    occupied: Boolean,
) {
    // 桌面投影 & 赛博工学椅背
    drawOval(
        color = Color.Black.copy(alpha = if (palette.isLight) 0.08f else 0.20f),
        topLeft = Offset(dx + 2f, dy + 21f),
        size = Size(32f, 4f),
    )
    drawRoundRect(
        color = palette.furnitureRim.copy(alpha = 0.7f),
        topLeft = Offset(dx + 12f, dy + 22f),
        size = Size(12f, 4.5f),
        cornerRadius = CornerRadius(1.8f, 1.8f),
    )
    // 机械键盘垫 & 发光鼠标
    drawRoundRect(
        color = palette.screenBg.copy(alpha = 0.85f),
        topLeft = Offset(dx + 10f, dy + 13f),
        size = Size(13f, 3.8f),
        cornerRadius = CornerRadius(0.8f, 0.8f),
    )
    drawLine(
        color = palette.accentPrimary.copy(alpha = if (occupied) 0.7f else 0.35f),
        start = Offset(dx + 11.2f, dy + 14.9f),
        end = Offset(dx + 21.8f, dy + 14.9f),
        strokeWidth = 0.6f,
    )
    drawOval(
        color = if (occupied) palette.accentPrimary else palette.furnitureRim,
        topLeft = Offset(dx + 25f, dy + 13.8f),
        size = Size(2.4f, 3f),
    )
    // 桌面咖啡杯
    drawCircle(
        color = palette.accentWarm.copy(alpha = 0.85f),
        radius = 1.3f,
        center = Offset(dx + 5.5f, dy + 14.5f),
    )
}

internal fun DrawScope.drawDeckGlassColumns(roomW: Float, roomH: Float, palette: CyberStudioPalette) {
    val colColor = palette.accentPrimary.copy(alpha = 0.25f)
    drawRect(colColor, Offset(1.5f, 2f), Size(2f, roomH - 4f))
    drawRect(colColor, Offset(roomW - 3.5f, 2f), Size(2f, roomH - 4f))
}
