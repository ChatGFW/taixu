package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import top.wkbin.taixu.feature.chat.R
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranchKind
import top.wkbin.taixu.harness.session.ConversationBranchTreeService
import top.wkbin.taixu.ui.miuix.RuntimeTheme

private data class CachedNodeText(
    val badge: TextLayoutResult?,
    val name: TextLayoutResult,
    val message: TextLayoutResult,
    val stats: TextLayoutResult,
)

private data class CachedEdge(
    val path: Path,
    val start: Offset,
    val showDot: Boolean,
)

@Composable
internal fun BranchGraphCanvas(
    nodes: List<BranchTreeNode>,
    layout: BranchGraphLayout,
    scale: Float,
    offset: Offset,
    selectedLane: String?,
    statsTemplate: String,
) {
    val textMeasurer = rememberTextMeasurer()
    val rootBadge = stringResource(R.string.chat_branch_root_badge)
    val currentBadge = stringResource(R.string.chat_branch_current_badge)
    val busyBadge = stringResource(R.string.chat_branch_busy_badge)
    val faultBadge = stringResource(R.string.chat_branch_fault_badge)
    val noUserMessage = stringResource(R.string.chat_branch_no_user_message)
    val density = LocalDensity.current
    val primary = RuntimeTheme.colorScheme.primary
    val onPrimary = RuntimeTheme.colorScheme.onPrimary
    val surface = RuntimeTheme.colorScheme.surface
    val messageColor = RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.86f)
    val onSurface = RuntimeTheme.colorScheme.onSurface
    val onSurfaceVariant = RuntimeTheme.colorScheme.onSurfaceVariant
    val tertiary = RuntimeTheme.colorScheme.tertiary
    val secondary = RuntimeTheme.colorScheme.secondary
    val error = RuntimeTheme.colorScheme.error
    val onTertiary = RuntimeTheme.colorScheme.onTertiary
    val onError = RuntimeTheme.colorScheme.onError
    val statsById = remember(nodes, statsTemplate) {
        nodes.associate { it.laneName to statsTemplate.format(it.messageCount, it.toolCallCount) }
    }
    val childCount = remember(nodes) {
        nodes.groupingBy { it.parentName ?: "" }.eachCount()
    }
    // 平移/缩放只改变画布变换，不应每帧重复测量文字与重建边 Path；仅在节点/布局/主题变化时重算。
    val textByNode = remember(
        nodes, layout.nodeWidth, statsTemplate, textMeasurer, density,
        rootBadge, currentBadge, busyBadge, faultBadge, noUserMessage,
        primary, onPrimary, surface, messageColor, onSurface, onSurfaceVariant, tertiary, error, onTertiary, onError,
    ) {
        with(density) {
            val nodeW = layout.nodeWidth
            val badgeMaxWidth = (nodeW - 20.dp.toPx()).toInt()
            nodes.associate { node ->
                val light = node.isBusy || node.faulted || node.isCurrent
                val nameColor = if (light) onPrimary else onSurface
                val statsColor = if (light) onPrimary.copy(alpha = 0.85f) else onSurfaceVariant
                val badgeColor = if (light) onPrimary.copy(alpha = 0.92f) else onSurfaceVariant
                val badges = buildList {
                    if (node.kind == ConversationBranchKind.MAIN) add(rootBadge)
                    if (node.isCurrent) add(currentBadge)
                    if (node.isBusy) add(busyBadge)
                    if (node.faulted) add(faultBadge)
                }.joinToString(" · ")
                val badge = if (badges.isNotEmpty()) textMeasurer.measure(
                    text = badges,
                    style = TextStyle(fontSize = 9.sp, color = badgeColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = badgeMaxWidth),
                ) else null
                val nameMaxWidth = (nodeW - 20.dp.toPx() - (badge?.size?.width ?: 0) - 6.dp.toPx())
                    .coerceAtLeast(24.dp.toPx()).toInt()
                val name = textMeasurer.measure(
                    text = node.name.ifBlank { ConversationBranchTreeService.DEFAULT_BRANCH_NAME },
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = nameColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = nameMaxWidth),
                )
                val nodeMessageColor = when {
                    node.isBusy -> onTertiary.copy(alpha = 0.9f)
                    node.faulted -> onError.copy(alpha = 0.9f)
                    node.isCurrent -> onPrimary.copy(alpha = 0.9f)
                    else -> messageColor
                }
                val message = textMeasurer.measure(
                    text = node.lastUserMessage.ifBlank { noUserMessage },
                    style = TextStyle(fontSize = 10.sp, color = nodeMessageColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = (nodeW - 24.dp.toPx()).toInt()),
                )
                val stats = textMeasurer.measure(
                    text = statsById[node.laneName].orEmpty(),
                    style = TextStyle(fontSize = 10.sp, color = statsColor),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = (nodeW - 24.dp.toPx()).toInt()),
                )
                node.laneName to CachedNodeText(badge, name, message, stats)
            }
        }
    }
    val edges = remember(nodes, layout, childCount, onSurfaceVariant, density) {
        with(density) {
            val nodeW = layout.nodeWidth
            val nodeH = layout.nodeHeight
            nodes.mapNotNull { node ->
                val parentName = node.parentName ?: return@mapNotNull null
                val from = layout.positions[parentName] ?: return@mapNotNull null
                val to = layout.positions[node.laneName] ?: return@mapNotNull null
                val start = Offset(from.x + nodeW / 2f, from.y + nodeH)
                val end = Offset(to.x + nodeW / 2f, to.y)
                val midY = (start.y + end.y) / 2f
                CachedEdge(
                    path = Path().apply {
                        moveTo(start.x, start.y)
                        cubicTo(start.x, midY, end.x, midY, end.x, end.y)
                    },
                    start = start,
                    showDot = (childCount[parentName] ?: 0) > 1,
                )
            }
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        withTransform({
            translate(offset.x, offset.y)
            scale(scale, scale, pivot = Offset.Zero)
        }) {
            val nodeW = layout.nodeWidth
            val nodeH = layout.nodeHeight
            val edgeColor = onSurfaceVariant.copy(alpha = 0.5f)
            val edgeStroke = 2.dp.toPx()
            edges.forEach { edge ->
                drawPath(edge.path, edgeColor, style = Stroke(width = edgeStroke))
                if (edge.showDot) drawCircle(edgeColor, radius = 3.dp.toPx(), center = edge.start)
            }
            nodes.forEach { node ->
                val origin = layout.positions[node.laneName] ?: return@forEach
                val selected = node.laneName == selectedLane
                val fill = when {
                    node.isBusy -> tertiary.copy(alpha = 0.92f)
                    node.faulted -> error.copy(alpha = 0.88f)
                    node.isCurrent -> primary
                    else -> surface
                }
                val outline = when {
                    selected || node.isCurrent -> primary
                    else -> onSurfaceVariant.copy(alpha = 0.35f)
                }
                val outlineWidth = when {
                    selected -> 3.dp.toPx()
                    node.isCurrent -> 2.dp.toPx()
                    else -> 1.2f.dp.toPx()
                }
                val corner = CornerRadius(14.dp.toPx(), 14.dp.toPx())
                drawRoundRect(color = fill, topLeft = origin, size = Size(nodeW, nodeH), cornerRadius = corner)
                drawRoundRect(color = outline, topLeft = origin, size = Size(nodeW, nodeH), cornerRadius = corner, style = Stroke(width = outlineWidth))
                val text = textByNode[node.laneName] ?: return@forEach
                drawText(text.name, topLeft = Offset(origin.x + 12.dp.toPx(), origin.y + 10.dp.toPx()))
                text.badge?.let { badge ->
                    drawText(badge, topLeft = Offset(origin.x + nodeW - 10.dp.toPx() - badge.size.width, origin.y + 12.dp.toPx()))
                }
                drawText(text.message, topLeft = Offset(origin.x + 12.dp.toPx(), origin.y + 31.dp.toPx()))
                drawText(text.stats, topLeft = Offset(origin.x + 12.dp.toPx(), origin.y + 52.dp.toPx()))
            }
        }
    }
}
