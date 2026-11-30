package top.wkbin.taixu.ui.git

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 泳道与分支配色复用语义色板 */
private const val MAX_LANES = 10
private val LANE_WIDTH = 14.dp
private val ROW_HEIGHT = 62.dp

private fun laneColor(laneColors: List<Color>, lane: Int): Color =
    laneColors[lane.coerceIn(0, laneColors.lastIndex)]

/**
 * 单行提交：左侧泳道图（穿线 + 合并/分叉斜线 + 节点），右侧哈希/refs/主题/作者/时间。
 */
@Composable
internal fun CommitGraphRow(row: GitCommitRow) {
    val laneColors = semanticColors().categorical
    val clamped: (Int) -> Int = { it.coerceIn(0, MAX_LANES - 1) }
    val graphWidth = LANE_WIDTH * minOf(row.laneCount.coerceAtLeast(row.lane + 1), MAX_LANES)

    Row(Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
        Canvas(
            modifier = Modifier
                .width(graphWidth)
                .fillMaxHeight(),
        ) {
            val laneW = LANE_WIDTH.toPx()
            val height = size.height
            val centerY = height / 2
            val stroke = 2.dp.toPx()
            fun x(lane: Int): Float = laneW * clamped(lane) + laneW / 2

            val nodeColor = laneColor(laneColors, row.lane)

            // 上半段：无关泳道竖直穿过
            row.preStraight.forEach { lane ->
                drawLine(laneColor(laneColors, lane), Offset(x(lane), 0f), Offset(x(lane), centerY), stroke)
            }
            // 上半段：本泳道竖线进入节点
            drawLine(nodeColor, Offset(x(row.lane), 0f), Offset(x(row.lane), centerY), stroke)
            // 上半段：合并点（其他泳道斜向汇入节点）
            row.mergeInPositions.forEach { lane ->
                drawLine(nodeColor, Offset(x(lane), 0f), Offset(x(row.lane), centerY), stroke)
            }
            // 节点圆点（有子提交的外环 + 实心核）
            drawCircle(nodeColor, radius = 4.5.dp.toPx(), center = Offset(x(row.lane), centerY))
            drawCircle(Color.White.copy(alpha = 0.85f), radius = 1.8.dp.toPx(), center = Offset(x(row.lane), centerY))

            // 下半段：无关泳道竖直穿过
            row.postStraight.forEach { lane ->
                drawLine(laneColor(laneColors, lane), Offset(x(lane), centerY), Offset(x(lane), height), stroke)
            }
            // 下半段：连向各父提交（同泳道竖线 / 分叉斜线）
            row.parentLanes.forEach { lane ->
                drawLine(nodeColor, Offset(x(row.lane), centerY), Offset(x(lane), height), stroke)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = row.shortHash,
                    style = RuntimeTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = laneColor(laneColors, row.lane),
                )
                // refs 最多 3 个，避免长徽章（origin/HEAD 等）把日期挤出换行
                row.refs.take(3).forEach { ref -> RefBadge(ref) }
                Spacer(Modifier.weight(1f))
                // 日期单行不换行：之前未限制 maxLines 导致 "09-14" 被挤成 "09/-1/4" 三行
                Text(
                    text = formatDate(row.commitTime),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                )
            }
            Text(
                text = row.subject.ifBlank { "(no message)" },
                style = RuntimeTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = RuntimeTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.author,
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RefBadge(ref: GitRefLabel) {
    val sem = semanticColors()
    val (tint, label) = when (ref.type) {
        GitRefType.HEAD -> sem.warning to "HEAD"
        GitRefType.BRANCH -> sem.agent to ref.name
        GitRefType.REMOTE -> RuntimeTheme.colorScheme.primary to ref.name
        GitRefType.TAG -> sem.success to ref.name
    }
    Surface(
        color = tint.copy(alpha = 0.12f),
        shape = RuntimeTheme.shapes.tiny,
        modifier = Modifier.widthIn(max = 80.dp),
    ) {
        Text(
            text = label,
            style = RuntimeTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

private fun formatDate(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
