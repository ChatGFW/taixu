package top.wkbin.taixu.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface

/**
 * 多图全屏看图：左右滑动切换，单图仍可双指缩放、下拉关闭。
 *
 * - 1x 时的横向拖动交给 [HorizontalPager] 翻页，放大后由当前页接管；
 * - 顶部 chrome 的计数显示「当前页 / 总数」；
 * - 进入/退出共用同一套缩放淡入淡出动画，返回键、返回按钮、下拉都走 [close] 路径。
 */
@Composable
fun LocalImageGalleryDialog(
    models: List<Any>,
    initialIndex: Int = 0,
    contentDescription: String? = null,
    onDismiss: () -> Unit,
) {
    if (models.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safeInitial = initialIndex.coerceIn(0, models.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial) { models.size }
    var chromeVisible by remember { mutableStateOf(false) }
    var contentVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { contentVisible = true }
    val enterAlpha by animateFloatAsState(
        targetValue = if (contentVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (contentVisible) 200 else 170),
        label = "galleryEnterAlpha",
    )
    val enterScale by animateFloatAsState(
        targetValue = if (contentVisible) 1f else 0.92f,
        animationSpec = tween(durationMillis = if (contentVisible) 240 else 190),
        label = "galleryEnterScale",
    )
    val close: () -> Unit = {
        if (contentVisible) {
            contentVisible = false
            scope.launch {
                delay(190)
                onDismiss()
            }
        } else {
            // 首帧前（contentVisible 尚未置位）收到返回：直接关闭，避免「按了没反应」
            onDismiss()
        }
    }
    val isDark = RuntimeTheme.colorScheme.surface.luminance() < 0.5f
    // chrome 隐藏时底部是纯黑背景，图标要转成浅色
    val lightSystemBars = !isDark && chromeVisible

    Dialog(
        // 返回键一次直接关闭，不做「先唤回工具栏」的两段式
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = Color.Transparent, modifier = Modifier.fillMaxSize()) {
            // 必须挂在 Dialog 自己的 window 上，才能接管系统栏
            ImageViewerSystemBars(chromeVisible = chromeVisible, lightSystemBars = lightSystemBars)
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = enterAlpha
                        scaleX = enterScale
                        scaleY = enterScale
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { chromeVisible = !chromeVisible })
                    },
            ) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val model = models[page]
                    ZoomableImagePage(
                        request = remember(model) { imageRequest(context, model) },
                        stateKey = model,
                        contentDescription = contentDescription,
                        onDismissByDrag = close,
                    )
                }
                ViewerTopChrome(
                    chromeVisible = chromeVisible,
                    onBack = close,
                    modifier = Modifier.align(Alignment.TopCenter),
                    counterText = if (models.size > 1) {
                        "${pagerState.currentPage + 1} / ${models.size}"
                    } else {
                        null
                    },
                )
            }
        }
    }
}
