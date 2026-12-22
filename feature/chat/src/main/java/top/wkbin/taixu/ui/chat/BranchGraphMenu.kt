package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranchTreeService
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/** 长按节点后弹出的紧凑菜单：重命名 / 新建子分支 / 转为新会话 / 删除分支。 */
@Composable
internal fun BranchLongPressMenu(
    node: BranchTreeNode,
    isRoot: Boolean,
    running: Boolean,
    modifier: Modifier = Modifier,
    onRename: () -> Unit,
    onCreateChild: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .width(204.dp)
            .shadow(10.dp, shape)
            .squircleBackground(RuntimeTheme.colorScheme.surface, 16.dp)
            .squircleBorder(1.dp, RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f), 16.dp)
            .padding(vertical = 4.dp),
    ) {
        Text(
            node.name.ifBlank { ConversationBranchTreeService.DEFAULT_BRANCH_NAME },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            fontSize = 12.sp,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        BranchMenuRow(RuntimeIconName.Edit, stringResource(R.string.chat_branch_rename), onClick = onRename)
        BranchMenuRow(
            RuntimeIconName.Plus,
            stringResource(R.string.chat_branch_new_child),
            enabled = !running,
            onClick = onCreateChild,
        )
        if (!isRoot) {
            BranchMenuRow(
                RuntimeIconName.Trash,
                stringResource(R.string.chat_branch_delete),
                enabled = !running && !node.isBusy && !node.isCurrent,
                danger = true,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun BranchMenuRow(
    icon: RuntimeIconName,
    label: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> RuntimeTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        danger -> RuntimeTheme.colorScheme.error
        else -> RuntimeTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RuntimeIcon(icon, Modifier.size(18.dp), tint)
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            fontSize = 14.sp,
            color = if (danger && enabled) RuntimeTheme.colorScheme.error else RuntimeTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Normal,
        )
    }
}

/**
 * 画布统一手势：拖拽平移、双指捏合缩放（以双指中心为焦点）、单击、双击、长按。
 * 位移超过 touchSlop 才进入拖拽，长按超时触发菜单且松手后不再触发点击。
 */
internal suspend fun PointerInputScope.detectBranchGraphGestures(
    hitTest: (Offset) -> String?,
    onTap: (String?) -> Unit,
    onDoubleTap: (String?) -> Unit,
    onLongPress: (String) -> Unit,
    onPan: (Offset) -> Unit,
    onTransform: (zoom: Float, pan: Offset, centroid: Offset) -> Unit,
) {
    var lastTapTime = 0L
    var lastTapLane: String? = null
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val downPos = down.position
        var lastPos = downPos
        var moved = false
        var transformed = false
        var longPressFired = false
        var multiTouch = false
        val slop = viewConfiguration.touchSlop
        while (true) {
            val timeout = if (!moved && !transformed && !longPressFired) {
                viewConfiguration.longPressTimeoutMillis
            } else {
                200L
            }
            val event = withTimeoutOrNull(timeout) { awaitPointerEvent() }
            if (event == null) {
                if (!moved && !transformed && !longPressFired) {
                    longPressFired = true
                    val lane = hitTest(downPos)
                    if (lane != null) onLongPress(lane)
                }
                continue
            }
            if (event.changes.size > 1) {
                multiTouch = true
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()
                val centroid = event.calculateCentroid(useCurrent = true)
                if (zoom != 1f || pan != Offset.Zero) {
                    transformed = true
                    onTransform(zoom, pan, centroid)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
                if (event.changes.none { it.pressed }) {
                    transformed = true
                    break
                }
                continue
            }
            val change = event.changes.first()
            if (multiTouch) {
                multiTouch = false
                transformed = true
                if (change.pressed) {
                    lastPos = change.position
                    continue
                }
                break
            }
            if (change.pressed) {
                val delta = change.position - lastPos
                if (!moved && (change.position - downPos).getDistance() > slop) moved = true
                if (moved && !longPressFired) {
                    onPan(delta)
                    change.consume()
                }
                lastPos = change.position
            } else {
                if (!moved && !transformed && !longPressFired) {
                    val lane = hitTest(change.position)
                    val now = change.uptimeMillis
                    if (lastTapLane == lane && now > lastTapTime &&
                        now - lastTapTime <= viewConfiguration.doubleTapTimeoutMillis
                    ) {
                        onDoubleTap(lane)
                        lastTapTime = 0L
                        lastTapLane = null
                    } else {
                        onTap(lane)
                        lastTapTime = now
                        lastTapLane = lane
                    }
                }
                break
            }
        }
    }
}
