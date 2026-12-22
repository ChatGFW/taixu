package top.wkbin.taixu.runtime.browser.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 浏览器当前可见标签页的「出借」协调器（共浏览）：
 * 用户在某一页发起对话时，先登记出借意向（[offer]）；对应任务开跑时认领（[claim]），
 * 就绪后绑定任务侧回调（[bind]）。同一时刻最多出借一份。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 * - 任务结束（[end]）：归还标签，页面留在用户眼前；
 * - 可见标签切换（[swapped]，如弹窗打开/关闭）：借出目标同步切换；
 * - 用户关闭页面（[closing]）：优先交给任务收养继续使用，收养失败再由浏览器销毁；
 * - 用户触碰页面（[touched]）：通知任务侧（据此暂停自动操作）。
 *
 * 约定在主线程或调用方串行化上下文中调用。
 */
class PageLoans<T : Any> {
    /** 借用标签的任务侧回调。 */
    interface Borrower<T : Any> {
        /** 接管 [tab] 作为当前工作标签；无法接管返回 `false`。 */
        fun take(tab: T): Boolean

        /** 归还 [tab]（任务结束或被收回）。 */
        fun giveBack(tab: T)

        /** 借出标签从 [prev] 切换为 [next]。 */
        fun swap(prev: T, next: T)

        /** 用户关闭页面时尝试收养 [tab] 继续独立使用；收不下返回 `false`。 */
        fun adopt(tab: T): Boolean

        /** 用户亲手触碰了借出中的页面。 */
        fun touched()
    }

    /** 一份进行中的出借记录。 */
    class Loan<T : Any> internal constructor(
        val conversationId: String,
        val runKey: String,
        tab: T,
    ) {
        var tab: T = tab
            internal set
        var touches: Int = 0
            internal set
        internal var borrower: Borrower<T>? = null
    }

    private val lock = Any()
    private var offered: String? = null
    private var loan: Loan<T>? = null
    internal var onLoanCleared: (() -> Unit)? = null

    private val _lentTo = MutableStateFlow<String?>(null)
    /** 当前借出页面的对话 ID；未借出时为 `null`。 */
    val lentTo: StateFlow<String?> = _lentTo.asStateFlow()

    /** 当前进行中的出借记录；无则为 `null`。 */
    val current: Loan<T>? get() = synchronized(lock) { loan }

    /** 登记借出意向给 [conversationId] 的下一个任务（覆盖先前意向）。 */
    fun offer(conversationId: String) = synchronized(lock) {
        offered = conversationId
    }

    /** 已登记但尚未认领的对话 ID。 */
    val offeredTo: String? get() = synchronized(lock) { offered }

    /** 页面消失或取消时撤回未认领的意向。 */
    fun withdraw() = synchronized(lock) {
        offered = null
    }

    /**
     * 对话 [conversationId] 的任务 [runKey] 开跑时认领当前可见标签 [tab]。
     * 仅当意向匹配、[tab] 非空且当前未借出时成功，并消费掉意向。
     */
    fun claim(conversationId: String, runKey: String, tab: T?): Loan<T>? = synchronized(lock) {
        if (offered != conversationId || tab == null || loan != null) return null
        offered = null
        Loan(conversationId, runKey, tab).also {
            loan = it
            _lentTo.value = conversationId
        }
    }

    /**
     * 任务侧准备完毕后绑定 [borrower] 并接管标签。
     * 若出借已被撤销或 [Borrower.take] 返回 `false`，则作废本次出借并返回 `false`。
     */
    fun bind(l: Loan<T>, borrower: Borrower<T>): Boolean {
        val tab = synchronized(lock) {
            if (loan !== l) return false
            l.tab
        }
        if (!borrower.take(tab)) {
            val cleared = synchronized(lock) {
                if (loan === l) { clearLocked(); true } else false
            }
            if (cleared) onLoanCleared?.invoke()
            return false
        }
        return synchronized(lock) {
            if (loan !== l) {
                false
            } else {
                l.borrower = borrower
                true
            }
        }
    }

    /** 任务 [runKey] 结束：若为当前借用者则归还标签。 */
    fun end(runKey: String) {
        val l = synchronized(lock) {
            val cur = loan?.takeIf { it.runKey == runKey } ?: return
            clearLocked()
            cur
        }
        onLoanCleared?.invoke()
        l.borrower?.giveBack(l.tab)
    }

    /** 可见标签从 [prev] 切换到 [next]：若借出的正是 [prev] 则同步切换。 */
    fun swapped(prev: T, next: T) {
        val b = synchronized(lock) {
            val l = loan?.takeIf { it.tab == prev } ?: return
            l.tab = next
            l.borrower
        }
        b?.swap(prev, next)
    }

    /**
     * 用户关闭标签 [tab]：若任务收养成功返回 `true`（调用方勿销毁该标签），否则返回 `false`。
     * 仅在关闭的是当前借出标签时结束出借并清理意向，避免误清无关 pending offer。
     */
    fun closing(tab: T): Boolean {
        val l = synchronized(lock) {
            val cur = loan?.takeIf { it.tab == tab } ?: return false
            offered = null
            clearLocked()
            cur
        }
        onLoanCleared?.invoke()
        val b = l.borrower ?: return false
        if (b.adopt(tab)) return true
        b.giveBack(tab)
        return false
    }

    /** 用户触碰了标签 [tab]：递增计数并通知借用任务。 */
    fun touched(tab: T) {
        val b = synchronized(lock) {
            val l = loan?.takeIf { it.tab == tab } ?: return
            l.touches++
            l.borrower
        }
        b?.touched()
    }

    private fun clearLocked() {
        loan = null
        _lentTo.value = null
    }
}
