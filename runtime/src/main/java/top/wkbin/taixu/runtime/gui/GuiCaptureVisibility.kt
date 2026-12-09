package top.wkbin.taixu.runtime.gui

/**
 * 重叠截屏/动作期的悬浮窗隐藏引用计数锁（净室移植自 dsh-Go `CaptureVisibility`）：
 * 当多个协程或截屏请求重叠触发“暂时隐藏悬浮窗”时，只有计数归零才会发出恢复信号，
 * 避免前一个请求提前恢复悬浮窗导致后一个截图把太墟自身悬浮框拍进画面。
 */
class GuiCaptureVisibility {
    private var holds: Int = 0

    @get:Synchronized
    val hidden: Boolean
        get() = holds > 0

    @get:Synchronized
    val holdCount: Int
        get() = holds

    /** 申请一次隐藏；返回 true 表示状态由"可见"切换为"隐藏"，需真正 detach 悬浮窗。 */
    @Synchronized
    fun acquireHide(): Boolean {
        val before = holds > 0
        holds++
        return !before
    }

    /** 释放一次隐藏；仅当全部隐藏请求归零时返回 true（幂等，0 时继续释放不报错）。 */
    @Synchronized
    fun releaseHide(): Boolean {
        if (holds <= 0) return false
        holds--
        return holds == 0
    }

    @Synchronized
    fun reset(): Boolean {
        val wasHidden = holds > 0
        holds = 0
        return wasHidden
    }
}
