package top.wkbin.taixu.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import top.wkbin.taixu.feature.components.R
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.abs
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator as CircularProgressIndicator

private const val MAX_SCALE = 6f
private const val DISMISS_THRESHOLD_DP = 140
private const val FADE_DISTANCE_DP = 360

/**
 * 单张图片的可缩放页面（不含 Dialog 与顶栏）：双指 1–6x 缩放、放大态平移、1x 单指下拉关闭。
 *
 * 1x 状态的**横向**拖动不消费事件，交给外层 [androidx.compose.foundation.pager.HorizontalPager]
 * 做左右翻页；放大状态才由本页接管全部拖动。
 */
@Composable
internal fun ZoomableImagePage(
    request: ImageRequest,
    stateKey: Any?,
    contentDescription: String?,
    onDismissByDrag: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var scale by remember(stateKey) { mutableFloatStateOf(1f) }
    var offsetX by remember(stateKey) { mutableFloatStateOf(0f) }
    var panOffsetY by remember(stateKey) { mutableFloatStateOf(0f) }
    // 只在 graphicsLayer lambda 内读取：拖动帧只失效渲染层，不重组 Coil 图片
    var dismissOffsetY by remember(stateKey) { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { DISMISS_THRESHOLD_DP.dp.toPx() }
    val fadeDistancePx = with(density) { FADE_DISTANCE_DP.dp.toPx() }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val progress = (abs(dismissOffsetY) / fadeDistancePx).coerceIn(0f, 1f)
                    alpha = 1f - progress * 0.82f
                }
                .background(Color.Black),
        )
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val progress = (abs(dismissOffsetY) / fadeDistancePx).coerceIn(0f, 1f)
                    val dismissScale = 1f - progress * 0.14f
                    scaleX = scale * dismissScale
                    scaleY = scale * dismissScale
                    translationX = offsetX
                    translationY = panOffsetY + dismissOffsetY
                    alpha = 1f - progress * 0.72f
                }
                .onSizeChanged { viewportSize = it }
                .pointerInput(request.data) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        // 超过 touchSlop 才接管拖动，避免轻微抖动抢走翻页手势
                        // 超过 touchSlop 才接管拖动，并锁定本次手势方向（1=纵向下拉关闭，2=横向交给 pager）
                        var dragStarted = false
                        var dragAxis = 0
                        var accumulatedOffset = Offset.Zero
                        var pointersStillPressed: Boolean
                        do {
                            val event = awaitPointerEvent()
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val pressedPointers = event.changes.count { it.pressed }
                            val nextScale = (scale * zoomChange).coerceIn(1f, MAX_SCALE)
                            val isZooming = pressedPointers > 1 || abs(zoomChange - 1f) > 0.001f
                            var handled = false
                            if (!isZooming && !dragStarted) {
                                accumulatedOffset += panChange
                                if (accumulatedOffset.getDistance() > viewConfiguration.touchSlop) {
                                    dragStarted = true
                                    dragAxis = if (abs(accumulatedOffset.y) >= abs(accumulatedOffset.x)) 1 else 2
                                }
                            }

                            if (isZooming || scale > 1.01f || nextScale > 1.01f) {
                                scale = nextScale
                                dismissOffsetY = 0f
                                if (scale <= 1.01f) {
                                    scale = 1f
                                    offsetX = 0f
                                    panOffsetY = 0f
                                } else if (dragStarted || isZooming) {
                                    // 放大态平移限制在图片边界内，避免拖出黑边
                                    val maxX = ((scale - 1f) * viewportSize.width) / 2f
                                    val maxY = ((scale - 1f) * viewportSize.height) / 2f
                                    offsetX = (offsetX + panChange.x).coerceIn(-maxX, maxX)
                                    panOffsetY = (panOffsetY + panChange.y).coerceIn(-maxY, maxY)
                                }
                                handled = true
                            } else if (dragStarted && dragAxis == 1) {
                                // 1x 下单指纵向拖动 = 下拉关闭；横向留给翻页，不在中途改向
                                dismissOffsetY += panChange.y
                                handled = true
                            }

                            if (handled) {
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                            pointersStillPressed = event.changes.any { it.pressed }
                        } while (pointersStillPressed)

                        if (scale <= 1.01f && abs(dismissOffsetY) >= dismissThresholdPx) {
                            onDismissByDrag()
                        } else if (dismissOffsetY != 0f) {
                            val startOffset = dismissOffsetY
                            scope.launch {
                                Animatable(startOffset).animateTo(0f, spring()) {
                                    dismissOffsetY = value
                                }
                            }
                        }
                    }
                },
        ) {
            when (painter.state.collectAsState().value) {
                is AsyncImagePainter.State.Error -> Text(
                    text = stringResource(R.string.components_md_image_load_failed),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
                is AsyncImagePainter.State.Success -> Image(
                    painter = painter,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                else -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(32.dp),
                    color = Color.White,
                )
            }
        }
    }
}
