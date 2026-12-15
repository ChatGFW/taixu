package top.wkbin.taixu.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.XuanCatMood
import top.wkbin.taixu.core.model.XuanCatState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

/**
 * 顶部「太墟灵动岛」小玄猫胶囊视图：
 * - 收起态：紧凑药丸胶囊（小玄猫矢量形象 + 单行状态 + 情绪角标）；
 * - 展开态：状态详情与快捷操作（回太墟 / 悬浮窗 / 撸一下 / 停止任务）。
 */
@Composable
fun TaiXuXuanCatIslandPill(
    state: XuanCatState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onPet: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenFloatingChat: () -> Unit,
    onStopTask: () -> Unit,
) {
    val colors = RuntimeTheme.colorScheme
    val borderTint = when (state.mood) {
        XuanCatMood.ALERT -> colors.error.copy(alpha = 0.55f)
        XuanCatMood.WORKING, XuanCatMood.THINKING, XuanCatMood.LISTENING -> colors.primary.copy(alpha = 0.55f)
        else -> colors.outlineVariant.copy(alpha = 0.55f)
    }

    Surface(
        shape = if (expanded) RuntimeTheme.shapes.large else CircleShape,
        color = colors.surfaceContainerHigh.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, borderTint),
        shadowElevation = 0.dp,
        modifier = Modifier
            .widthIn(min = 160.dp, max = 332.dp)
            .clickable(onClick = onToggleExpanded),
    ) {
        if (!expanded) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TaiXuXuanCat(
                    mood = state.mood,
                    size = 30.dp,
                    onClick = onPet,
                )
                Text(
                    text = state.statusText,
                    style = RuntimeTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        } else {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TaiXuXuanCat(
                        mood = state.mood,
                        size = 44.dp,
                        onClick = onPet,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = state.statusText,
                            style = RuntimeTheme.typography.titleSmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = state.detailText.ifBlank { "小玄猫 · ${state.mood.label}" }
                        Text(
                            text = sub,
                            style = RuntimeTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IslandQuickChip(label = "撸一下", onClick = onPet)
                    IslandQuickChip(label = "悬浮窗", onClick = onOpenFloatingChat)
                    IslandQuickChip(label = "回太墟", onClick = onOpenApp)
                    if (state.active) {
                        IslandQuickChip(label = "停止", destructive = true, onClick = onStopTask)
                    }
                }
            }
        }
    }
}

/**
 * 侧边可拖拽「贴边小玄猫桌宠」徽章：
 * - 支持自由拖动，松手吸附屏边；
 * - 静置半隐贴边探头（[peekHidden] == true），轻点恢复展示、再点展开快捷操作气泡。
 */
@Composable
fun TaiXuXuanCatPetBadge(
    state: XuanCatState,
    dockedOnLeft: Boolean,
    peekHidden: Boolean,
    showQuickMenu: Boolean,
    onTap: () -> Unit,
    onPet: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenFloatingChat: () -> Unit,
    onDragBy: (dx: Float, dy: Float) -> Unit,
    onDragEnd: () -> Unit,
    peekOutFraction: Float = 0f,
    idleDimEnabled: Boolean = true,
) {
    val colors = RuntimeTheme.colorScheme
    val clampedOut = peekOutFraction.coerceIn(0f, 1f)
    val peekSide = when {
        !peekHidden -> 0
        clampedOut > 0.35f -> 0
        dockedOnLeft -> -1
        else -> 1
    }
    val catAlpha = when {
        !peekHidden || !idleDimEnabled -> 1f
        else -> 0.72f + 0.28f * clampedOut
    }
    val catSize = if (peekHidden && idleDimEnabled && clampedOut < 0.2f) 48.dp else 60.dp

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.pointerInput(Unit) {
            detectDragGestures(
                onDragEnd = onDragEnd,
                onDragCancel = onDragEnd,
                onDrag = { change, dragAmount ->
                    change.consume()
                    onDragBy(dragAmount.x, dragAmount.y)
                },
            )
        },
    ) {
        if (!dockedOnLeft && showQuickMenu && !peekHidden) {
            PetQuickMenuBubble(state, onPet, onOpenFloatingChat, onOpenApp)
        }

        // 桌宠本体：无底板、无阴影，猫咪直接"站"在屏幕上；贴边时周期探头张望。
        TaiXuXuanCat(
            mood = state.mood,
            size = catSize,
            dockedPeekSide = peekSide,
            onClick = onTap,
            modifier = Modifier.graphicsLayer {
                alpha = catAlpha
                if (peekHidden && clampedOut > 0f) {
                    val shiftPx = 18.dp.toPx() * clampedOut
                    translationX = if (dockedOnLeft) shiftPx else -shiftPx
                }
            },
        )

        if (dockedOnLeft && showQuickMenu && !peekHidden) {
            PetQuickMenuBubble(state, onPet, onOpenFloatingChat, onOpenApp)
        }
    }
}

@Composable
private fun PetQuickMenuBubble(
    state: XuanCatState,
    onPet: () -> Unit,
    onOpenFloatingChat: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val colors = RuntimeTheme.colorScheme
    Surface(
        shape = RuntimeTheme.shapes.medium,
        color = colors.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
        shadowElevation = 0.dp,
        modifier = Modifier.widthIn(max = 220.dp),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = state.statusText,
                style = RuntimeTheme.typography.labelMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IslandQuickChip(label = "撸猫", onClick = onPet)
                IslandQuickChip(label = "悬浮窗", onClick = onOpenFloatingChat)
                IslandQuickChip(label = "回太墟", onClick = onOpenApp)
            }
        }
    }
}

@Composable
private fun IslandQuickChip(
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = RuntimeTheme.colorScheme
    val container = if (destructive) colors.errorContainer else colors.secondaryContainer
    val content = if (destructive) colors.onErrorContainer else colors.onSecondaryContainer
    Surface(
        shape = RuntimeTheme.shapes.small,
        color = container,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = RuntimeTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
