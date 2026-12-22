package top.wkbin.taixu.runtime.browser.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 共浏览触控暂停守卫：把用户真实触碰与 [PageLoans] 出借生命周期联动。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * - 当页面正被任务借用（[activeLoanSession] 非空）且用户按下触摸（[onUserTouchDown]）时，
 *   立即将 [pausedByUserTouch] 置为 `true`，并通知 [pageLoans]；
 * - 只有显式调用 [resumeAfterTouch]（或当前出借结束）时才解除暂停；
 * - 宿主可通过 [onTouchPauseChanged] 回调联动 UI 横幅或全局共浏览闸门。
 */
class BrowserCoBrowsingTouchGuard(
    val pageLoans: PageLoans<String> = PageLoans(),
    private val onTouchPauseChanged: ((Boolean) -> Unit)? = null,
) {
    private val lock = Any()
    private val _pausedByUserTouch = MutableStateFlow(false)
    val pausedByUserTouch: StateFlow<Boolean> = _pausedByUserTouch.asStateFlow()

    init {
        pageLoans.onLoanCleared = { setPaused(false) }
    }

    /** 当前借出页面的对话 ID；未借出时为 `null`。 */
    val activeLoanSession: StateFlow<String?> get() = pageLoans.lentTo

    /** 若因用户触碰而暂停共浏览，返回 `true`。 */
    fun isPausedForTouch(): Boolean = _pausedByUserTouch.value

    /**
     * 用户在 [tabId] 上发起触摸按下事件（如 `ACTION_DOWN`）。
     * 仅当该标签页当前正被任务借用时才触发暂停与借用方通知。
     */
    fun onUserTouchDown(tabId: String) {
        val current = pageLoans.current ?: return
        if (current.tab != tabId) return
        pageLoans.touched(tabId)
        setPaused(true)
    }

    /** 用户交还控制权后解除触碰暂停状态。 */
    fun resumeAfterTouch() {
        setPaused(false)
    }

    /** 任务结束时归还出借并同步清除触碰暂停状态。 */
    fun endLoan(runKey: String) {
        val wasOwned = pageLoans.current?.runKey == runKey
        pageLoans.end(runKey)
        if (wasOwned) setPaused(false)
    }

    /** 页面关闭时委托 [PageLoans.closing]，并在出借结束时清除触碰暂停状态。 */
    fun closingTab(tabId: String): Boolean {
        val wasOwned = pageLoans.current?.tab == tabId
        val adopted = pageLoans.closing(tabId)
        if (wasOwned) setPaused(false)
        return adopted
    }

    private fun setPaused(paused: Boolean) {
        val callback = synchronized(lock) {
            if (_pausedByUserTouch.value == paused) return
            _pausedByUserTouch.value = paused
            onTouchPauseChanged
        }
        callback?.invoke(paused)
    }
}
