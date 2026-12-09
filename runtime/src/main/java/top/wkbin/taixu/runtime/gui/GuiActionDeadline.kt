package top.wkbin.taixu.runtime.gui

import android.os.SystemClock

/**
 * 单次 GUI 调用的绝对单调时钟截止闸门（净室移植自 dsh-Go ActionDeadline）：
 * - 在真正派发物理手势前检查是否已超时；超时且尚未落手时直接抛出 [Expired]，
 *   防止主线程卡顿或异步调度延迟后把旧坐标点到已经切换的新页面上。
 */
class GuiActionDeadline(
    val deadlineElapsedMs: Long?,
    private val nowElapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    @Volatile
    var expired: Boolean = false
        private set

    private var dispatched: Boolean = false

    class Expired(val dispatched: Boolean) : RuntimeException("GUI 操作已超过单次调用截止时间")

    fun permits(): Boolean {
        if (expired) return false
        val deadline = deadlineElapsedMs ?: return true
        if (nowElapsedMs() < deadline) return true
        expired = true
        return false
    }

    fun check() {
        if (!permits()) throw Expired(dispatched)
    }

    /** 仅在物理动作落手前调用一次；已起手的手势可完成收尾避免触摸状态卡死。 */
    fun markBeforeDispatch() {
        check()
        dispatched = true
    }
}
