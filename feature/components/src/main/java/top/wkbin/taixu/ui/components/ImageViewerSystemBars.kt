package top.wkbin.taixu.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay

/**
 * 系统栏接管：只操作「承载当前 composition 的那个窗口」。
 *
 * 关键点（上一版把 App 全局状态栏弄丢的根因）：
 * - 绝不再去拿 Activity 的 window。Dialog 里的 view 拿到的是 Dialog 自己的
 *   WindowInsetsController，Dialog 关闭时窗口销毁，不可能污染 Activity。
 * - 快照只在拿到 controller 时取一次，退出时按快照还原明暗并重新显示系统栏。
 * - 不写 `decorView.systemUiVisibility`，避免覆盖宿主原有的 edge-to-edge 配置。
 */
@Composable
fun ImageViewerSystemBars(chromeVisible: Boolean, lightSystemBars: Boolean) {
    val view = LocalView.current
    val controller = remember(view) { ViewCompat.getWindowInsetsController(view) }
    val initialLightBars = remember(controller) { controller?.isAppearanceLightStatusBars }

    DisposableEffect(controller) {
        onDispose {
            controller?.applySystemBars(visible = true, light = initialLightBars ?: lightSystemBars)
        }
    }

    LaunchedEffect(controller, chromeVisible, lightSystemBars) {
        controller ?: return@LaunchedEffect
        controller.applySystemBars(visible = chromeVisible, light = lightSystemBars)
        if (chromeVisible) return@LaunchedEffect
        // 部分 ROM 首帧会重置窗口 insets，补两次保持沉浸
        delay(80)
        controller.applySystemBars(visible = false, light = lightSystemBars)
        delay(200)
        controller.applySystemBars(visible = false, light = lightSystemBars)
    }
}

private fun WindowInsetsControllerCompat.applySystemBars(visible: Boolean, light: Boolean) {
    isAppearanceLightStatusBars = light
    isAppearanceLightNavigationBars = light
    if (visible) {
        show(WindowInsetsCompat.Type.systemBars())
    } else {
        hide(WindowInsetsCompat.Type.systemBars())
    }
}
