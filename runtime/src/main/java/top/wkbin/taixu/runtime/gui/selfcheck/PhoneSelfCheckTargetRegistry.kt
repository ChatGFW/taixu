package top.wkbin.taixu.runtime.gui.selfcheck

import java.lang.ref.WeakReference

/**
 * 自检靶场单活跃 Ticket 注册表：
 * 任何外部非法或不匹配活跃 runId 的拉起都会被 [PhoneSelfCheckTargetActivity] 立刻拒绝退出；
 * 结束或超时后由 [Ticket.close] 强制关闭物理靶场 Activity，确保不残留界面。
 */
internal object PhoneSelfCheckTargetRegistry {
    private val lock = Any()
    private var activeTicket: Ticket? = null

    class Ticket internal constructor(
        val runId: String,
        val fullMode: Boolean,
    ) {
        @Volatile
        var attachedDisplayId: Int = -1
            private set

        @Volatile
        var attachedTaskId: Int = -1
            private set

        @Volatile
        var tapCount: Int = 0
            private set

        @Volatile
        var currentInputText: String = ""
            private set

        @Volatile
        var closed: Boolean = false
            private set

        private var activityRef: WeakReference<PhoneSelfCheckTargetActivity>? = null

        fun attachActivity(activity: PhoneSelfCheckTargetActivity, displayId: Int, taskId: Int): Boolean {
            synchronized(lock) {
                if (closed || activeTicket !== this) return false
                activityRef = WeakReference(activity)
                attachedDisplayId = displayId
                attachedTaskId = taskId
                return true
            }
        }

        fun detachActivity(activity: PhoneSelfCheckTargetActivity) {
            synchronized(lock) {
                if (activityRef?.get() === activity) {
                    activityRef = null
                }
            }
        }

        fun onButtonTapped(): Int {
            val next = tapCount + 1
            tapCount = next
            return next
        }

        fun onTextChanged(text: String) {
            currentInputText = text
        }

        fun close() {
            val activityToFinish: PhoneSelfCheckTargetActivity?
            synchronized(lock) {
                if (closed) return
                closed = true
                activityToFinish = activityRef?.get()
                activityRef = null
                if (activeTicket === this) {
                    activeTicket = null
                }
            }
            activityToFinish?.let { act ->
                act.runOnUiThread {
                    if (!act.isFinishing && !act.isDestroyed) {
                        act.finishAndRemoveTask()
                    }
                }
            }
        }
    }

    fun openTicket(runId: String, fullMode: Boolean): Ticket {
        require(PhoneSelfCheckContract.validRunId(runId)) { "无效的自检 runId" }
        val previous: Ticket?
        val created = Ticket(runId, fullMode)
        synchronized(lock) {
            previous = activeTicket
            activeTicket = created
        }
        previous?.close()
        return created
    }

    fun findActive(runId: String?): Ticket? {
        if (!PhoneSelfCheckContract.validRunId(runId)) return null
        return synchronized(lock) {
            activeTicket?.takeIf { !it.closed && it.runId == runId }
        }
    }
}
