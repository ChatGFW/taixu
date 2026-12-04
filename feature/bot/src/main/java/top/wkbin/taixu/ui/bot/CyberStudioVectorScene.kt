package top.wkbin.taixu.ui.bot

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.sin

/**
 * 赛博指挥舱高清矢量场景绘制：
 * 直接在 [OfficeSceneSpec] 房间坐标系下以 Compose Vector Canvas 绘制，任意缩放下保持锐利，
 * 并根据工位占用与交互状态呈现动态全息光影。
 */
internal fun DrawScope.drawCyberStudioScene(
    scene: OfficeSceneSpec,
    palette: CyberStudioPalette,
    actors: List<OfficeActor>,
    interactionAt: Map<String, Long>,
    nowMs: Long,
    originX: Float,
    originY: Float,
    scale: Float,
    motionEnabled: Boolean = true,
) {
    drawRect(
        brush = Brush.verticalGradient(listOf(palette.backdropTop, palette.backdropBottom)),
    )
    drawGrandCyberBackdrop(palette, nowMs, originX, originY, scale, motionEnabled)
    val roomW = PixelOfficeRoom.WIDTH.toFloat()
    val roomH = PixelOfficeScene.HEIGHT.toFloat()
    val pulse = (sin(nowMs / 650.0).toFloat() + 1f) * 0.5f

    withTransform({
        translate(left = originX, top = originY)
        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
    }) {
        drawBackdropGrid(roomW, roomH, palette)
        drawDecks(roomW, roomH, palette, pulse)
        drawLobbyDeck(palette, pulse)
        drawThinkDeck(scene, palette, pulse)
        drawWorkDeck(scene, palette, actors, pulse)
        drawRestDeck(scene, palette, interactionAt, nowMs, pulse)
    }
}

private fun DrawScope.drawBackdropGrid(roomW: Float, roomH: Float, palette: CyberStudioPalette) {
    var x = 0f
    while (x <= roomW) {
        drawLine(palette.gridLine, Offset(x, 0f), Offset(x, roomH), strokeWidth = 0.35f)
        x += 12f
    }
    var y = 0f
    while (y <= roomH) {
        drawLine(palette.gridLine, Offset(0f, y), Offset(roomW, y), strokeWidth = 0.35f)
        y += 12f
    }
}

private fun DrawScope.drawDecks(roomW: Float, roomH: Float, palette: CyberStudioPalette, pulse: Float) {
    val decks = listOf(
        0f to 62f,
        68f to 108f,
        182f to 128f,
        316f to (roomH - 322f),
    )
    decks.forEach { (top, height) ->
        val floorTop = top + height - 34f
        drawRoundRect(
            color = palette.deckFill,
            topLeft = Offset(2f, top + 2f),
            size = Size(roomW - 4f, height - 4f),
            cornerRadius = CornerRadius(4f, 4f),
        )
        drawRoundRect(
            color = palette.deckBorder,
            topLeft = Offset(2f, top + 2f),
            size = Size(roomW - 4f, height - 4f),
            cornerRadius = CornerRadius(4f, 4f),
            style = Stroke(width = 0.7f),
        )
        drawRect(
            brush = Brush.verticalGradient(
                listOf(palette.deckFill.copy(alpha = 0.45f), palette.deckFill),
                startY = floorTop,
                endY = top + height,
            ),
            topLeft = Offset(2f, floorTop),
            size = Size(roomW - 4f, top + height - floorTop),
        )
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(
                    palette.accentSecondary.copy(alpha = 0.35f),
                    palette.accentPrimary.copy(alpha = 0.65f + 0.25f * pulse),
                    palette.accentSecondary.copy(alpha = 0.35f),
                ),
            ),
            start = Offset(4f, top + height),
            end = Offset(roomW - 4f, top + height),
            strokeWidth = 1.1f,
        )
        // 玻璃斜向高光反光条
        drawLine(
            color = Color.White.copy(alpha = if (palette.isLight) 0.35f else 0.09f),
            start = Offset(14f, top + 4f),
            end = Offset(34f, top + height - 8f),
            strokeWidth = 2.2f,
        )
    }
    drawDeckGlassColumns(roomW, roomH, palette)
}

private fun DrawScope.drawLobbyDeck(palette: CyberStudioPalette, pulse: Float) {
    // 赛博机房机柜（左侧 x=8..44, y=14..56）
    drawRoundRect(
        color = palette.furnitureBody,
        topLeft = Offset(8f, 14f),
        size = Size(34f, 42f),
        cornerRadius = CornerRadius(2.5f, 2.5f),
    )
    drawRoundRect(
        color = palette.furnitureRim,
        topLeft = Offset(8f, 14f),
        size = Size(34f, 42f),
        cornerRadius = CornerRadius(2.5f, 2.5f),
        style = Stroke(width = 0.6f),
    )
    for (row in 0..4) {
        val ry = 18f + row * 7.2f
        drawRoundRect(
            color = palette.screenBg,
            topLeft = Offset(11f, ry),
            size = Size(28f, 5f),
            cornerRadius = CornerRadius(1f, 1f),
        )
        val ledColor = when (row % 3) {
            0 -> palette.accentPrimary
            1 -> palette.accentSuccess
            else -> palette.accentSecondary
        }
        drawCircle(
            color = ledColor.copy(alpha = 0.55f + 0.45f * ((pulse + row * 0.2f) % 1f)),
            radius = 1.1f,
            center = Offset(14f, ry + 2.5f),
        )
        drawRect(
            color = ledColor.copy(alpha = 0.4f),
            topLeft = Offset(18f, ry + 1.8f),
            size = Size(14f, 1.4f),
        )
    }

    // 赛博全景天际线视窗（右侧 x=116..184, y=10..52）
    val wx = 116f
    val wy = 10f
    val ww = 68f
    val wh = 42f
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(palette.skyTop, palette.skyBottom), wy, wy + wh),
        topLeft = Offset(wx, wy),
        size = Size(ww, wh),
        cornerRadius = CornerRadius(3f, 3f),
    )
    // 远景建筑轮廓
    val farHeights = listOf(16f, 24f, 14f, 28f, 20f, 18f, 26f)
    farHeights.forEachIndexed { idx, bh ->
        val bx = wx + 3f + idx * 9f
        drawRect(
            color = palette.cityFar,
            topLeft = Offset(bx, wy + wh - bh),
            size = Size(7.5f, bh),
        )
        drawCircle(
            color = palette.accentPrimary.copy(alpha = 0.4f + 0.4f * pulse),
            radius = 0.8f,
            center = Offset(bx + 3.5f, wy + wh - bh + 2.5f),
        )
    }
    // 近景建筑 + 霓虹窗格
    val nearHeights = listOf(12f, 20f, 15f, 22f, 13f)
    nearHeights.forEachIndexed { idx, bh ->
        val bx = wx + 5f + idx * 12f
        drawRect(
            color = palette.cityNear,
            topLeft = Offset(bx, wy + wh - bh),
            size = Size(9f, bh),
        )
        drawRect(
            color = palette.accentWarm.copy(alpha = 0.55f),
            topLeft = Offset(bx + 2f, wy + wh - bh + 3f),
            size = Size(2f, 1.5f),
        )
        drawRect(
            color = palette.accentPrimary.copy(alpha = 0.6f),
            topLeft = Offset(bx + 5f, wy + wh - bh + 6f),
            size = Size(2f, 1.5f),
        )
    }
    drawRoundRect(
        color = palette.accentPrimary.copy(alpha = 0.65f),
        topLeft = Offset(wx, wy),
        size = Size(ww, wh),
        cornerRadius = CornerRadius(3f, 3f),
        style = Stroke(width = 0.8f),
    )
}

private fun DrawScope.drawThinkDeck(scene: OfficeSceneSpec, palette: CyberStudioPalette, pulse: Float) {
    // 全息战略白板区域背景光晕
    val board = scene.boards.task.bounds
    val bx = board.x.toFloat() - 2f
    val by = PixelOfficeScene.y(board.y.toFloat()) - 2f
    drawRoundRect(
        color = palette.accentPrimary.copy(alpha = 0.08f + 0.05f * pulse),
        topLeft = Offset(bx, by),
        size = Size(board.width.toFloat() + 4f, board.height.toFloat() + 4f),
        cornerRadius = CornerRadius(4f, 4f),
    )

    // 圆形/椭圆全息会议桌（x=108..172, y=110..136）
    val ty = PixelOfficeScene.y(110f)
    drawOval(
        brush = Brush.radialGradient(
            listOf(palette.accentPrimary.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(140f, ty + 14f),
            radius = 36f,
        ),
        topLeft = Offset(104f, ty - 4f),
        size = Size(72f, 36f),
    )
    drawOval(
        color = palette.furnitureBody,
        topLeft = Offset(108f, ty + 2f),
        size = Size(64f, 24f),
    )
    drawOval(
        color = palette.accentPrimary.copy(alpha = 0.6f),
        topLeft = Offset(108f, ty + 2f),
        size = Size(64f, 24f),
        style = Stroke(width = 0.8f),
    )
    drawOval(
        color = palette.accentSecondary.copy(alpha = 0.45f + 0.3f * pulse),
        topLeft = Offset(124f, ty + 8f),
        size = Size(32f, 12f),
        style = Stroke(width = 0.6f),
    )
}

private fun DrawScope.drawWorkDeck(
    scene: OfficeSceneSpec,
    palette: CyberStudioPalette,
    actors: List<OfficeActor>,
    pulse: Float,
) {
    scene.desks.forEach { desk ->
        val dx = desk.x.toFloat()
        val dy = PixelOfficeScene.y(desk.y.toFloat())
        val occupied = actors.any {
            kotlin.math.abs(it.x - (desk.x + 18)) < 16 && kotlin.math.abs(it.y - PixelOfficeScene.y(desk.y + 12f)) < 18
        }
        val glowAlpha = if (occupied) 0.26f + 0.14f * pulse else 0.10f
        // 工位全息光晕
        drawOval(
            brush = Brush.radialGradient(
                listOf(palette.accentPrimary.copy(alpha = glowAlpha), Color.Transparent),
                center = Offset(dx + 18f, dy + 14f),
                radius = 28f,
            ),
            topLeft = Offset(dx - 8f, dy - 6f),
            size = Size(52f, 38f),
        )
        // 赛博曲面桌面
        drawRoundRect(
            color = palette.furnitureBody,
            topLeft = Offset(dx, dy + 8f),
            size = Size(36f, 14f),
            cornerRadius = CornerRadius(2.5f, 2.5f),
        )
        drawRoundRect(
            color = if (occupied) palette.accentPrimary.copy(alpha = 0.75f) else palette.furnitureRim,
            topLeft = Offset(dx, dy + 8f),
            size = Size(36f, 14f),
            cornerRadius = CornerRadius(2.5f, 2.5f),
            style = Stroke(width = 0.7f),
        )
        // 双全息显示器
        drawRoundRect(
            color = palette.screenBg,
            topLeft = Offset(dx + 4f, dy),
            size = Size(13f, 9f),
            cornerRadius = CornerRadius(1.2f, 1.2f),
        )
        drawRoundRect(
            color = palette.screenBg,
            topLeft = Offset(dx + 19f, dy),
            size = Size(13f, 9f),
            cornerRadius = CornerRadius(1.2f, 1.2f),
        )
        val screenTint = Color(desk.screenColor).copy(alpha = if (occupied) 0.85f else 0.45f)
        drawLine(screenTint, Offset(dx + 6f, dy + 3f), Offset(dx + 14f, dy + 3f), strokeWidth = 0.9f)
        drawLine(palette.accentPrimary.copy(alpha = 0.6f), Offset(dx + 6f, dy + 5.5f), Offset(dx + 12f, dy + 5.5f), strokeWidth = 0.8f)
        drawLine(palette.accentSecondary.copy(alpha = 0.7f), Offset(dx + 21f, dy + 3f), Offset(dx + 29f, dy + 3f), strokeWidth = 0.9f)
        drawLine(screenTint, Offset(dx + 21f, dy + 5.5f), Offset(dx + 27f, dy + 5.5f), strokeWidth = 0.8f)
        // 桌沿灯带 + 桌面工学椅/键鼠/咖啡杯细节
        drawLine(
            color = if (occupied) palette.accentPrimary else palette.accentSecondary.copy(alpha = 0.4f),
            start = Offset(dx + 3f, dy + 21.5f),
            end = Offset(dx + 33f, dy + 21.5f),
            strokeWidth = 0.8f,
        )
        drawCyberDeskProps(dx, dy, palette, occupied)
    }
}

private fun DrawScope.drawRestDeck(
    scene: OfficeSceneSpec,
    palette: CyberStudioPalette,
    interactionAt: Map<String, Long>,
    nowMs: Long,
    pulse: Float,
) {
    val sy = PixelOfficeScene.y(352f)
    drawRoundRect(palette.furnitureBody, Offset(14f, sy), Size(46f, 20f), CornerRadius(4f, 4f))
    drawRoundRect(palette.accentSecondary.copy(alpha = 0.55f), Offset(14f, sy), Size(46f, 20f), CornerRadius(4f, 4f), style = Stroke(width = 0.7f))
    // 能量咖啡吧台（对应 scene.coffeeMachines）
    scene.coffeeMachines.forEach { machine ->
        val mx = machine.x.toFloat()
        val my = PixelOfficeScene.y(machine.y.toFloat())
        val active = (interactionAt[machine.id] ?: 0L) > 0L
        if (active) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(palette.accentWarm.copy(alpha = 0.35f + 0.25f * pulse), Color.Transparent),
                    center = Offset(mx + 6f, my + 8f),
                    radius = 18f,
                ),
                radius = 18f,
                center = Offset(mx + 6f, my + 8f),
            )
        }
        drawRoundRect(
            color = palette.furnitureBody,
            topLeft = Offset(mx, my),
            size = Size(13f, 16f),
            cornerRadius = CornerRadius(2f, 2f),
        )
        drawRoundRect(
            color = if (active) palette.accentWarm else palette.accentPrimary.copy(alpha = 0.6f),
            topLeft = Offset(mx, my),
            size = Size(13f, 16f),
            cornerRadius = CornerRadius(2f, 2f),
            style = Stroke(width = 0.7f),
        )
        drawRect(
            color = palette.accentWarm.copy(alpha = if (active) 0.95f else 0.5f),
            topLeft = Offset(mx + 3f, my + 4f),
            size = Size(7f, 4f),
        )
    }
    // 发光玻璃阶梯（x=8..36, y=400..430）
    val stY = PixelOfficeScene.y(400f)
    for (step in 0..3) {
        val stepY = stY + step * 7f
        drawRoundRect(
            color = palette.accentPrimary.copy(alpha = 0.14f + step * 0.04f),
            topLeft = Offset(8f + step * 3f, stepY),
            size = Size(24f, 4.5f),
            cornerRadius = CornerRadius(1f, 1f),
        )
        drawLine(
            color = palette.accentPrimary.copy(alpha = 0.55f),
            start = Offset(8f + step * 3f, stepY),
            end = Offset(32f + step * 3f, stepY),
            strokeWidth = 0.6f,
        )
    }
    drawCyberArcadeCabinet(palette, (interactionAt["cyber-arcade-egg"] ?: 0L) > 0L)
    // 赛博猫咪互动光环
    scene.cats.forEach { cat ->
        if ((interactionAt[cat.id] ?: 0L) > 0L) {
            val ringRadius = 10f + 4f * sin(nowMs / 160.0).toFloat()
            drawCircle(
                color = palette.accentSecondary.copy(alpha = 0.55f),
                radius = ringRadius,
                center = Offset(cat.x + 5f, PixelOfficeScene.y(cat.y.toFloat()) + 4f),
                style = Stroke(width = 0.9f),
            )
        }
    }
}
