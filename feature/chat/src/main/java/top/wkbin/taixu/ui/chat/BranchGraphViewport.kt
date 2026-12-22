package top.wkbin.taixu.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleBackground
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToInt
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranchKind
import top.wkbin.taixu.harness.session.ConversationBranchTreeService
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

internal data class BranchGraphTransform(
    val scale: Float = 1f,
    val offset: Offset = Offset.Zero,
)

internal data class BranchGraphLayout(
    val positions: Map<String, Offset>,
    val width: Float,
    val height: Float,
    val nodeWidth: Float,
    val nodeHeight: Float,
)

@Composable
internal fun BranchGraphViewport(
    nodes: List<BranchTreeNode>,
    statsTemplate: String,
    topInset: Dp = 0.dp,
    selectedLane: String?,
    menuLane: String?,
    running: Boolean,
    onSelect: (String) -> Unit,
    onEnter: (String) -> Unit,
    onLongPress: (String) -> Unit,
    onMenuDismiss: () -> Unit,
    onRenameNode: (BranchTreeNode) -> Unit,
    onCreateChildNode: (BranchTreeNode) -> Unit,
    onDeleteNode: (BranchTreeNode) -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val nodeWidth: Dp = 164.dp
    val nodeHeight: Dp = 80.dp
    val siblingGap: Dp = 18.dp
    val levelGap: Dp = 34.dp
    val padding: Dp = 20.dp
    val layout = remember(nodes, density) {
        computeVerticalTreeLayout(nodes, density, nodeWidth, nodeHeight, siblingGap, levelGap, padding)
    }
    val topInsetPx = with(density) { topInset.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var transform by remember { mutableStateOf(BranchGraphTransform()) }
    var fitted by remember(nodes.firstOrNull { it.kind == ConversationBranchKind.MAIN }?.laneName) { mutableStateOf(false) }
    var showHints by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(4_500); showHints = false }

    fun fitViewport() {
        if (viewport.width <= 0 || viewport.height <= 0) return
        val margin = with(density) { 12.dp.toPx() }
        val usableHeight = (viewport.height - topInsetPx).coerceAtLeast(1f)
        val fit = min(
            (viewport.width - margin * 2) / layout.width,
            (usableHeight - margin * 2) / layout.height,
        ).coerceIn(0.45f, 1f)
        transform = BranchGraphTransform(
            scale = fit,
            offset = Offset(
                (viewport.width - layout.width * fit) / 2f,
                topInsetPx + margin,
            ),
        )
    }

    fun locateCurrent() {
        val current = nodes.firstOrNull { it.isCurrent } ?: return
        val origin = layout.positions[current.laneName] ?: return
        val targetScale = transform.scale.coerceAtLeast(0.9f)
        val center = Offset(
            origin.x + layout.nodeWidth / 2f,
            origin.y + layout.nodeHeight / 2f,
        )
        transform = BranchGraphTransform(
            scale = targetScale,
            offset = Offset(
                viewport.width / 2f - center.x * targetScale,
                (topInsetPx + viewport.height) / 2f - center.y * targetScale,
            ),
        )
    }

    LaunchedEffect(layout, viewport) {
        if (viewport.width > 0 && !fitted) {
            fitted = true
            fitViewport()
        }
    }

    val hitTest: (Offset) -> String? = { viewportPos ->
        val canvasPos = (viewportPos - transform.offset) / transform.scale
        layout.positions.entries.firstOrNull { (_, origin) ->
            canvasPos.x >= origin.x && canvasPos.x <= origin.x + layout.nodeWidth &&
                canvasPos.y >= origin.y && canvasPos.y <= origin.y + layout.nodeHeight
        }?.key
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(layout, menuLane) {
                if (menuLane == null) detectBranchGraphGestures(
                    hitTest = hitTest,
                    onTap = { lane ->
                        showHints = false
                        if (lane != null) onSelect(lane)
                        onMenuDismiss()
                    },
                    onDoubleTap = { lane ->
                        showHints = false
                        if (lane != null) {
                            onMenuDismiss()
                            onEnter(lane)
                        } else {
                            fitViewport()
                        }
                    },
                    onLongPress = { lane ->
                        showHints = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongPress(lane)
                    },
                    onPan = { delta ->
                        showHints = false
                        transform = transform.copy(offset = transform.offset + delta)
                    },
                    onTransform = { zoom, pan, centroid ->
                        showHints = false
                        val old = transform.scale
                        val next = (old * zoom).coerceIn(0.45f, 2.5f)
                        val factor = next / old
                        val previousCentroid = centroid - pan
                        transform = BranchGraphTransform(
                            scale = next,
                            offset = centroid - (previousCentroid - transform.offset) * factor,
                        )
                    },
                )
            },
    ) {
        BranchGraphCanvas(
            nodes = nodes,
            layout = layout,
            scale = transform.scale,
            offset = transform.offset,
            selectedLane = selectedLane,
            statsTemplate = statsTemplate,
        )
        AnimatedVisibility(
            visible = showHints,
            modifier = Modifier.align(Alignment.BottomStart),
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(420)),
        ) {
            Column(
                modifier = Modifier
                    .padding(start = 16.dp, bottom = 14.dp)
                    .squircleBackground(RuntimeTheme.colorScheme.surface.copy(alpha = 0.72f), 12.dp)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val hintStyle = RuntimeTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp)
                val hintColor = RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                listOf(
                    R.string.chat_branch_graph_hint_fit,
                    R.string.chat_branch_graph_hint_switch,
                    R.string.chat_branch_graph_hint_menu,
                    R.string.chat_branch_graph_hint_pan,
                ).forEach { res ->
                    Text(stringResource(res), style = hintStyle, color = hintColor)
                }
            }
        }
        val menuNode = nodes.firstOrNull { it.laneName == menuLane }
        val menuOrigin = menuNode?.let { layout.positions[it.laneName] }
        if (menuNode != null && menuOrigin != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(menuNode.laneName) {
                        detectTapGestures { onMenuDismiss() }
                    },
            )
            val margin = 8.dp
            val gap = 8.dp
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    BranchLongPressMenu(
                        node = menuNode,
                        isRoot = menuNode.kind == ConversationBranchKind.MAIN,
                        running = running,
                        onRename = { onMenuDismiss(); onRenameNode(menuNode) },
                        onCreateChild = { onMenuDismiss(); onCreateChildNode(menuNode) },
                        onDelete = { onMenuDismiss(); onDeleteNode(menuNode) },
                    )
                },
            ) { measurables, constraints ->
                val placeable = measurables.first().measure(Constraints())
                val marginPx = with(density) { margin.toPx() }
                val gapPx = with(density) { gap.toPx() }
                val safeTop = (topInsetPx + marginPx).coerceAtLeast(marginPx)
                val safeBottom = (constraints.maxHeight - marginPx).coerceAtLeast(safeTop)
                val nodeLeft = menuOrigin.x * transform.scale + transform.offset.x
                val nodeTop = menuOrigin.y * transform.scale + transform.offset.y
                val nodeW = layout.nodeWidth * transform.scale
                val nodeH = layout.nodeHeight * transform.scale
                val maxX = (constraints.maxWidth - placeable.width - marginPx).coerceAtLeast(marginPx)
                val x = (nodeLeft + nodeW - placeable.width).coerceIn(marginPx, maxX)
                val belowTop = nodeTop + nodeH + gapPx
                val aboveTop = nodeTop - placeable.height - gapPx
                val spaceBelow = safeBottom - belowTop
                val spaceAbove = nodeTop - safeTop
                val y = when {
                    placeable.height <= spaceBelow -> belowTop
                    placeable.height <= spaceAbove -> aboveTop
                    spaceBelow >= spaceAbove -> safeBottom - placeable.height
                    else -> safeTop
                }
                val maxY = (safeBottom - placeable.height).coerceAtLeast(safeTop)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(
                        x = x.roundToInt().coerceIn(marginPx.roundToInt(), maxX.roundToInt()),
                        y = y.roundToInt().coerceIn(safeTop.roundToInt(), maxY.roundToInt()),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
                .shadow(4.dp, CircleShape)
                .background(RuntimeTheme.colorScheme.surface, CircleShape),
        ) {
            RuntimeIconButton(
                onClick = { locateCurrent() },
                modifier = Modifier.size(40.dp),
                contentDescription = stringResource(R.string.chat_branch_locate_current),
            ) {
                RuntimeIcon(
                    RuntimeIconName.Search,
                    Modifier.size(20.dp),
                    RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 自适应抽屉高度用：按当前树深度/节点宽高计算布局高度（dp）。 */
internal fun branchGraphContentHeight(nodes: List<BranchTreeNode>, density: Density): Dp {
    if (nodes.isEmpty()) return 0.dp
    val layout = computeVerticalTreeLayout(nodes, density, 164.dp, 80.dp, 18.dp, 34.dp, 20.dp)
    return with(density) { layout.height.toDp() }
}

private fun computeVerticalTreeLayout(
    nodes: List<BranchTreeNode>,
    density: Density,
    nodeWidth: Dp,
    nodeHeight: Dp,
    siblingGap: Dp,
    levelGap: Dp,
    padding: Dp,
): BranchGraphLayout = with(density) {
    val nodeW = nodeWidth.toPx()
    val nodeH = nodeHeight.toPx()
    val gap = siblingGap.toPx()
    val level = levelGap.toPx()
    val pad = padding.toPx()
    val root = nodes.firstOrNull { it.kind == ConversationBranchKind.MAIN } ?: nodes.first()
    val names = nodes.mapTo(mutableSetOf()) { it.laneName }
    val children = HashMap<String, MutableList<BranchTreeNode>>()
    nodes.forEach { node ->
        if (node.laneName == root.laneName) return@forEach
        val parent = node.parentName?.takeIf { it in names && it != node.laneName } ?: root.laneName
        children.getOrPut(parent) { mutableListOf() }.add(node)
    }
    val widths = HashMap<String, Float>()
    val visiting = mutableSetOf<String>()
    fun measure(lane: String): Float {
        if (!visiting.add(lane)) return nodeW
        val kids = children[lane].orEmpty().filter { it.laneName !in visiting }
        val kidsWidth = if (kids.isEmpty()) 0f else kids.sumOf { measure(it.laneName).toDouble() }.toFloat() + gap * (kids.size - 1)
        val width = maxOf(nodeW, kidsWidth)
        widths[lane] = width
        visiting.remove(lane)
        return width
    }
    measure(root.laneName)
    nodes.forEach { if (it.laneName !in widths) measure(it.laneName) }

    val positions = LinkedHashMap<String, Offset>()
    val placed = HashSet<String>()
    fun place(lane: String, left: Float, depth: Int) {
        if (!placed.add(lane)) return
        val width = widths[lane] ?: nodeW
        positions[lane] = Offset(left + width / 2f - nodeW / 2f, pad + depth * (nodeH + level))
        val kids = children[lane].orEmpty().filter { it.laneName !in placed }
        if (kids.isEmpty()) return
        val kidsWidth = kids.sumOf { (widths[it.laneName] ?: nodeW).toDouble() }.toFloat() + gap * (kids.size - 1)
        var cursor = left + (width - kidsWidth) / 2f
        kids.forEach { kid ->
            val kidWidth = widths[kid.laneName] ?: nodeW
            place(kid.laneName, cursor, depth + 1)
            cursor += kidWidth + gap
        }
    }
    place(root.laneName, pad, 0)
    nodes.forEach { node ->
        if (node.laneName !in placed) place(node.laneName, pad, 1)
    }
    val maxRight = positions.values.maxOfOrNull { it.x } ?: pad
    val maxBottom = positions.values.maxOfOrNull { it.y } ?: pad
    BranchGraphLayout(
        positions = positions,
        width = maxRight + nodeW + pad,
        height = maxBottom + nodeH + pad,
        nodeWidth = nodeW,
        nodeHeight = nodeH,
    )
}
