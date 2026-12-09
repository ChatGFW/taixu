package top.wkbin.taixu.mascot

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import kotlin.math.roundToInt

/**
 * 封装小玄猫全局悬浮窗的 `WindowManager` 附着/脱离（截图防遮挡）、灵动岛与桌宠布局切换及边缘吸附动画。
 */
internal class XuanCatOverlayWindow(
    context: Context,
    private val windowManager: WindowManager,
    metrics: DisplayMetrics,
    content: @Composable () -> Unit,
) {
    private val density = metrics.density
    private val screenWidthPx = metrics.widthPixels
    private val screenHeightPx = metrics.heightPixels
    private val lifecycleOwner = XuanCatOverlayLifecycleOwner().apply { onCreate() }

    private var petX: Int = (screenWidthPx - (76 * density)).roundToInt()
    private var petY: Int = (screenHeightPx * 0.24f).roundToInt()
    private var lastIslandLayout: Boolean? = null
    private var attached = false
    private var snapAnimator: ValueAnimator? = null

    private val windowParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        },
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = (10 * density).roundToInt()
    }

    private val composeView = ComposeView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
        lifecycleOwner.attach(this)
        setContent(content)
    }

    fun syncVisibilityAndMode(shouldShow: Boolean, islandMode: Boolean): Boolean {
        if (!shouldShow) {
            if (attached) {
                lifecycleOwner.onStop()
                runCatching { windowManager.removeViewImmediate(composeView) }
                attached = false
            }
            return false
        }
        val modeChanged = lastIslandLayout != islandMode
        if (modeChanged) {
            lastIslandLayout = islandMode
            applyLayoutForMode(islandMode)
            if (attached) {
                runCatching { windowManager.updateViewLayout(composeView, windowParams) }
            }
        }
        if (!attached) {
            runCatching {
                windowManager.addView(composeView, windowParams)
                lifecycleOwner.onStart()
                attached = true
            }
        }
        return modeChanged
    }

    fun dragPetBy(dx: Float, dy: Float) {
        snapAnimator?.cancel()
        val maxX = (screenWidthPx - (56 * density)).roundToInt().coerceAtLeast(0)
        val maxY = (screenHeightPx - (96 * density)).roundToInt().coerceAtLeast(0)
        petX = (petX + dx.roundToInt()).coerceIn(0, maxX)
        petY = (petY + dy.roundToInt()).coerceIn((24 * density).roundToInt(), maxY)
        windowParams.x = petX
        windowParams.y = petY
        if (attached) runCatching { windowManager.updateViewLayout(composeView, windowParams) }
    }

    fun snapPetToEdge(): Boolean {
        val targetLeft = petX < screenWidthPx / 2
        val targetX = if (targetLeft) (6 * density).roundToInt() else (screenWidthPx - (68 * density)).roundToInt()
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(petX, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                petX = anim.animatedValue as Int
                windowParams.x = petX
                if (attached) runCatching { windowManager.updateViewLayout(composeView, windowParams) }
            }
            start()
        }
        return targetLeft
    }

    fun destroy() {
        snapAnimator?.cancel()
        snapAnimator = null
        if (attached) {
            lifecycleOwner.onStop()
            runCatching { windowManager.removeViewImmediate(composeView) }
            attached = false
        }
        lifecycleOwner.onDestroy()
    }

    private fun applyLayoutForMode(island: Boolean) {
        if (island) {
            windowParams.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            windowParams.x = 0
            windowParams.y = (10 * density).roundToInt()
        } else {
            windowParams.gravity = Gravity.TOP or Gravity.START
            windowParams.x = petX
            windowParams.y = petY
        }
    }
}
