package top.wkbin.taixu.runtime.gui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.annotation.TargetApi
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Optional global-gesture backend. Active only when the user enables
 * [TaiXuGuiAccessibilityService] in system accessibility settings.
 */
object AccessibilityGestureBridge {
    @Volatile
    private var serviceRef: WeakReference<TaiXuGuiAccessibilityService>? = null

    internal fun attach(service: TaiXuGuiAccessibilityService) {
        serviceRef = WeakReference(service)
    }

    internal fun detach(service: TaiXuGuiAccessibilityService) {
        if (serviceRef?.get() === service) serviceRef = null
    }

    fun isAvailable(): Boolean = serviceRef?.get() != null

    fun tap(x: Int, y: Int, durationMs: Long = 50L): Boolean =
        dispatch(stroke(x, y, x, y, durationMs.coerceIn(1L, 5_000L)))

    fun longPress(x: Int, y: Int, durationMs: Long = 800L): Boolean =
        dispatch(stroke(x, y, x, y, durationMs.coerceIn(200L, 5_000L)))

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300L): Boolean =
        dispatch(stroke(x1, y1, x2, y2, durationMs.coerceIn(50L, 5_000L)))

    fun doubleTap(x: Int, y: Int, gapMs: Long = 80L): Boolean {
        if (!tap(x, y, 40L)) return false
        Thread.sleep(gapMs.coerceIn(40L, 400L))
        return tap(x, y, 40L)
    }

    private fun stroke(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): GestureDescription {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        return GestureDescription.Builder().addStroke(stroke).build()
    }

    private fun dispatch(gesture: GestureDescription): Boolean {
        val service = serviceRef?.get() ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val posted = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    ok.set(false)
                    done.countDown()
                }
            },
            null,
        )
        if (!posted) return false
        done.await(3, TimeUnit.SECONDS)
        return ok.get()
    }
}

/**
 * 最近的窗口状态变化信号与事件驱动等待器。
 * 复用 service 已订阅的 typeWindowStateChanged，不额外订阅高频的 ContentChanged
 * （滚动时事件量极大，会带来功耗与卡顿），也不抓取任何节点。
 */
internal object UiSettleSignal {
    @Volatile
    private var lastEventAt = 0L

    @Volatile
    private var coordinateRev = 0L

    @Volatile
    private var lastPkg = ""

    private val _sequence = MutableStateFlow(0L)
    val sequenceFlow: StateFlow<Long> get() = _sequence

    @Synchronized
    fun mark(
        packageName: String? = null,
        windowChanged: Boolean = true,
    ) {
        lastEventAt = SystemClock.uptimeMillis()
        val pkg = packageName?.trim().orEmpty()
        val pkgChanged = pkg.isNotEmpty() && pkg != lastPkg
        if (pkgChanged) {
            lastPkg = pkg
        }
        if (windowChanged || pkgChanged) {
            coordinateRev += 1L
        }
        _sequence.value = _sequence.value + 1L
    }

    fun lastEventAt(): Long = lastEventAt

    fun hasSignal(): Boolean = _sequence.value > 0L

    fun sequence(): Long = _sequence.value

    fun coordinateRevision(): Long = coordinateRev

    fun lastPackage(): String = lastPkg

    /**
     * 事件驱动等待界面进入静默状态：
     * 1) 在 [settleWindowMs] 内未收到任何窗口变化事件 -> 立即判定静止并返回 true；
     * 2) 收到事件后立即转入静默窗口检测：连续 [quietMs] 无新事件 -> 返回 true；
     * 3) 若持续抖动超过 [maxMs] -> 超时返回 false。
     */
    suspend fun awaitSettled(
        settleWindowMs: Long = 350L,
        quietMs: Long = 200L,
        maxMs: Long = 1_500L,
    ): Boolean {
        val startSeq = _sequence.value
        val firstChange = withTimeoutOrNull(settleWindowMs.coerceAtLeast(1L)) {
            _sequence.first { it != startSeq }
        } ?: return true

        var seenSeq = firstChange
        val deadlineMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) + maxMs.coerceAtLeast(1L)
        while (true) {
            val remaining = deadlineMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
            if (remaining <= 0L) return false
            val slice = minOf(quietMs.coerceAtLeast(1L), remaining)
            val next = withTimeoutOrNull(slice) {
                _sequence.first { it != seenSeq }
            } ?: return true
            seenSeq = next
        }
    }

    suspend fun awaitNextChange(timeoutMs: Long): Boolean {
        val before = _sequence.value
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            _sequence.first { it != before }
        } != null
    }

    @Synchronized
    fun resetForTest() {
        lastEventAt = 0L
        coordinateRev = 0L
        lastPkg = ""
        _sequence.value = 0L
    }
}

/**
 * Thin accessibility service used only as a global gesture injector.
 * Does not scrape UI; screen observation still uses privileged uiautomator dump.
 * 事件回调仅记录时间戳与包名修订号，供 [HostGuiController.awaitUiSettled] 判断界面稳定。
 */
class TaiXuGuiAccessibilityService : AccessibilityService() {
    private val focusObservation = FocusInputObservation()
    private var focusInputMethod: FocusInputMethod33? = null

    @Volatile
    private var destroyed = false

    @TargetApi(33)
    override fun onCreateInputMethod(): InputMethod =
        FocusInputMethod33(this, focusObservation).also {
            focusInputMethod = it
            if (destroyed) focusObservation.retire()
        }

    override fun onServiceConnected() {
        super.onServiceConnected()
        destroyed = false
        instance = WeakReference(this)
        AccessibilityGestureBridge.attach(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { focusInputMethod?.reconnect() }
        }
        Log.i(TAG, "GUI accessibility gesture service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null) {
            AccessibilityEventTextCache.record(event)
        }
        val eventType = event?.eventType ?: AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val windowChanged = (
            eventType and (
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOWS_CHANGED
                )
            ) != 0
        UiSettleSignal.mark(
            packageName = event?.packageName?.toString(),
            windowChanged = windowChanged,
        )
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        destroyed = true
        focusObservation.retire()
        focusInputMethod = null
        AccessibilityGestureBridge.detach(this)
        if (instance?.get() === this) instance = null
        super.onDestroy()
        Log.i(TAG, "GUI accessibility gesture service destroyed")
    }

    @TargetApi(33)
    internal fun captureFocusInput33(): FocusCapturedInput33? {
        if (destroyed || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return focusInputMethod?.capture()
    }

    companion object {
        private const val TAG = "TaiXu-GuiA11y"
        @Volatile
        private var instance: WeakReference<TaiXuGuiAccessibilityService>? = null

        fun performGlobal(action: Int): Boolean {
            val service = instance?.get() ?: return false
            return runCatching { service.performGlobalAction(action) }.getOrDefault(false)
        }

        /**
         * 对当前焦点输入框执行 ACTION_SET_TEXT，返回是否被目标控件接受。
         * 与 input text 不同，它直接设值而非合成按键事件，因此支持任意 Unicode（中文/emoji），
         * 也不依赖剪贴板与键盘快捷键。
         */
        fun setFocusedText(text: String): Boolean {
            val service = instance?.get() ?: return false
            return runCatching {
                val focused = service.rootInActiveWindow
                    ?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: return@runCatching false
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text,
                    )
                }
                focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
        }

        /** 读回当前焦点输入框的文本，用于校验文本是否真的写入；读不到返回 null */
        fun focusedText(): String? {
            val service = instance?.get() ?: return null
            return runCatching {
                service.rootInActiveWindow
                    ?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?.text
                    ?.toString()
            }.getOrNull()
        }

        /**
         * 内存直读指定显示屏（0=主屏，>0=分身虚拟屏）的无障碍节点树；
         * 服务未连接或窗口树为空时返回 null，供调用方降级到 uiautomator / 纯截图。
         */
        fun observeDisplay(displayId: Int = 0, onlyInteractive: Boolean = true): ScreenObservation? {
            val service = instance?.get() ?: return null
            return AccessibilityNodeTreeReader.readDisplayObservation(service, displayId, onlyInteractive)
        }

        internal suspend fun commitFocusedText33(text: String): FocusInputCommitOutcome {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                return FocusInputCommitOutcome(FocusInputCommitStatus.UNAVAILABLE, "需要 Android 13+")
            }
            return FocusInputDispatcher33.commitWithReadback(
                captureOnMain = { withContext(Dispatchers.Main) { instance?.get()?.captureFocusInput33() } },
                text = text,
            )
        }
    }
}

/** Map scroll direction to a swipe across the current display. */
fun ScrollDirection.toSwipe(
    width: Int,
    height: Int,
    distanceRatio: Float,
    durationMs: Long,
    anchorX: Int?,
    anchorY: Int?,
): GuiPrimitive.Swipe {
    val cx = (anchorX ?: (width / 2)).coerceIn(0, width.coerceAtLeast(1))
    val cy = (anchorY ?: (height / 2)).coerceIn(0, height.coerceAtLeast(1))
    val travel = (minOf(width, height) * distanceRatio.coerceIn(0.15f, 0.8f)).roundToInt()
    return when (this) {
        ScrollDirection.UP -> GuiPrimitive.Swipe(cx, cy + travel / 2, cx, cy - travel / 2, durationMs)
        ScrollDirection.DOWN -> GuiPrimitive.Swipe(cx, cy - travel / 2, cx, cy + travel / 2, durationMs)
        ScrollDirection.LEFT -> GuiPrimitive.Swipe(cx + travel / 2, cy, cx - travel / 2, cy, durationMs)
        ScrollDirection.RIGHT -> GuiPrimitive.Swipe(cx - travel / 2, cy, cx + travel / 2, cy, durationMs)
    }
}
