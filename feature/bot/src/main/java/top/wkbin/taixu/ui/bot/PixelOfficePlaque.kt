package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.feature.bot.R
import kotlin.math.roundToInt

/** Room pixels to dp, so a label stays the same size as the floor under it. */
internal fun roomDp(roomPx: Float, scale: Float, density: Density): Dp =
    (roomPx * scale / density.density).dp

/** Room pixels to sp. Dividing by font scale keeps pinch-zoom from fighting system text size. */
internal fun roomSp(roomPx: Float, scale: Float, density: Density): TextUnit {
    val px = roomPx * scale
    val sp = px / (density.density * density.fontScale.coerceAtLeast(0.5f))
    return sp.coerceAtLeast(0.5f).sp
}

internal fun officePlaqueColors(state: BotAvatarState, waiting: Boolean): Pair<Color, Color> {
    if (waiting) return Color(0xE62B1E12) to Color(0xFFFBBF24)
    return when (state) {
        BotAvatarState.EXECUTING, BotAvatarState.ACTIVE -> Color(0xE60B2239) to Color(0xFF38BDF8)
        BotAvatarState.THINKING -> Color(0xE622183B) to Color(0xFFC084FC)
        BotAvatarState.BLOCKED, BotAvatarState.FAILED -> Color(0xE63B1418) to Color(0xFFF87171)
        BotAvatarState.SUCCESS -> Color(0xE60D2B22) to Color(0xFF34D399)
        BotAvatarState.IDLE -> Color(0xE60F172A) to Color(0xFFCBD5E1)
    }
}

@Composable
internal fun PixelOfficeChip(
    name: String,
    text: String?,
    seconds: Int?,
    state: BotAvatarState,
    waiting: Boolean,
    bubbleTag: String?,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val (paper, ink) = officePlaqueColors(state, waiting)
    val nameSize = roomSp(3.2f, scale, density)
    val bodySize = roomSp(2.8f, scale, density)
    val wide = !text.isNullOrBlank() || seconds != null
    Surface(
        modifier = modifier
            .heightIn(max = roomDp(if (wide) 14f else 7f, scale, density))
            .clipToBounds()
            .then(if (bubbleTag != null) Modifier.testTag(bubbleTag) else Modifier),
        shape = RoundedCornerShape(roomDp(2.2f, scale, density)),
        color = paper,
        border = BorderStroke(roomDp(0.55f, scale, density), ink.copy(alpha = 0.55f)),
    ) {
        Column(
            Modifier
                .padding(
                    horizontal = roomDp(1.2f, scale, density),
                    vertical = roomDp(0.5f, scale, density),
                )
                .widthIn(max = roomDp(if (wide) 42f else 26f, scale, density)),
        ) {
            Text(
                text = name,
                color = ink,
                fontSize = nameSize,
                lineHeight = nameSize,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val line = when {
                seconds != null && !text.isNullOrBlank() -> "$text · $seconds"
                seconds != null -> seconds.toString()
                else -> text
            }
            if (!line.isNullOrBlank() && line != name) {
                Text(
                    text = line,
                    color = ink,
                    fontSize = bodySize,
                    lineHeight = bodySize,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun OfficeObjectiveBoard(
    objective: String?,
    panX: Float,
    panY: Float,
    scale: Float,
    board: OfficeBoardSpec = OfficeSceneSpec.Default.boards.objective,
    isLight: Boolean = true,
) {
    val density = LocalDensity.current
    Column(
        Modifier.offset {
            IntOffset(
                (panX + board.bounds.x * scale).roundToInt(),
                (panY + PixelOfficeScene.y(board.bounds.y.toFloat()) * scale).roundToInt(),
            )
        }.size(
            roomDp(board.bounds.width.toFloat(), scale, density),
            roomDp(board.bounds.height.toFloat(), scale, density),
        )
            .testTag("office-objective-board"),
    ) {
        Text(
            stringResource(R.string.fbot_pixel_office_banner),
            color = if (isLight) Color(0xFF0284C7) else Color(0xFF38BDF8),
            fontSize = roomSp(4.2f, scale, density),
            lineHeight = roomSp(5f, scale, density),
            maxLines = 1,
        )
        Text(
            stringResource(R.string.fbot_office_objective),
            color = if (isLight) Color(0xFF475569) else Color(0xFF94A3B8),
            fontSize = roomSp(2.8f, scale, density),
            lineHeight = roomSp(3.4f, scale, density),
            maxLines = 1,
        )
        if (!objective.isNullOrBlank()) {
            Text(
                objective,
                color = if (isLight) Color(0xFF0F172A) else Color(0xFFE2E8F0),
                fontSize = roomSp(3.5f, scale, density),
                lineHeight = roomSp(4.5f, scale, density),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
@Composable
internal fun OfficeScreenLabel(
    text: String,
    roomX: Int,
    roomY: Int,
    originX: Int,
    originY: Int,
    scale: Float,
) {
    val density = LocalDensity.current
    Text(
        text = text.take(6),
        color = Color(0xFF7DD3FC),
        fontSize = roomSp(3f, scale, density),
        lineHeight = roomSp(3f, scale, density),
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .offset {
                IntOffset(
                    originX + ((roomX) * scale).roundToInt(),
                    originY + ((roomY) * scale).roundToInt(),
                )
            }
            .widthIn(max = roomDp(16f, scale, density)),
    )
}
