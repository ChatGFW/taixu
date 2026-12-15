package top.wkbin.taixu.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface

/**
 * 单张图片的全屏看图 Dialog：沉浸式、轻点切换顶部 chrome、下拉或返回关闭，带进入/退出过渡动画。
 *
 * 手势与顶栏分别在 [ZoomableImagePage] / [ViewerTopChrome] 中，多图浏览见 [LocalImageGalleryDialog]。
 * 平台 [Dialog] 是有意为之（沉浸式看图），不要迁移到 RuntimeAlertDialog 卡片壳。
 */
@Composable
internal fun ZoomableImageViewer(
    request: ImageRequest,
    stateKey: Any?,
    contentDescription: String?,
    onDismiss: () -> Unit,
    initialChromeVisible: Boolean = false,
    actions: @Composable RowScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    var chromeVisible by remember(stateKey, initialChromeVisible) { mutableStateOf(initialChromeVisible) }
    var contentVisible by remember(stateKey) { mutableStateOf(false) }
    LaunchedEffect(stateKey) { contentVisible = true }
    val enterAlpha by animateFloatAsState(
        targetValue = if (contentVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (contentVisible) 200 else 170),
        label = "viewerEnterAlpha",
    )
    val enterScale by animateFloatAsState(
        targetValue = if (contentVisible) 1f else 0.92f,
        animationSpec = tween(durationMillis = if (contentVisible) 240 else 190),
        label = "viewerEnterScale",
    )
    val requestClose: () -> Unit = {
        if (contentVisible) {
            contentVisible = false
            scope.launch {
                delay(190)
                onDismiss()
            }
        } else {
            // 首帧前收到关闭：直接关掉，避免「按了没反应」
            onDismiss()
        }
    }
    val isDark = RuntimeTheme.colorScheme.surface.luminance() < 0.5f
    // chrome 隐藏时底部是纯黑背景，图标要转成浅色
    val lightSystemBars = !isDark && chromeVisible

    Dialog(
        // 返回键一次直接关闭
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(color = Color.Transparent, modifier = Modifier.fillMaxSize()) {
            // 必须挂在 Dialog 自己的 window 上，才能接管系统栏
            ImageViewerSystemBars(chromeVisible = chromeVisible, lightSystemBars = lightSystemBars)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = enterAlpha
                        scaleX = enterScale
                        scaleY = enterScale
                    }
                    .pointerInput(stateKey) {
                        detectTapGestures(onTap = { chromeVisible = !chromeVisible })
                    },
            ) {
                ZoomableImagePage(
                    request = request,
                    stateKey = stateKey,
                    contentDescription = contentDescription,
                    onDismissByDrag = requestClose,
                )
                ViewerTopChrome(
                    chromeVisible = chromeVisible,
                    onBack = requestClose,
                    modifier = Modifier.align(Alignment.TopCenter),
                    actions = actions,
                )
            }
        }
    }
}
