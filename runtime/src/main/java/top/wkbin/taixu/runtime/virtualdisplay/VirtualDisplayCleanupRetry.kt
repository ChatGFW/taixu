package top.wkbin.taixu.runtime.virtualdisplay

import java.util.concurrent.ConcurrentHashMap
import top.wkbin.taixu.core.common.logging.AppLogger

/**
 * 后台虚拟屏清理失败自愈器（净室移植自 dsh-Go `PhoneTaskSessions` / `TreeTransactions` 清理重试思路）：
 * 当上一次关闭虚拟屏时 `shutdown()` 抛异常未能确认释放，记录待回收控制器；
 * 下次同一会话申请建屏前优先重试释放旧屏，确认回收后再按当前授权准备新通道（只重试清理，不重放动作）。
 */
internal class VirtualDisplayCleanupRetry<T : Any>(
    private val logger: AppLogger? = null,
    private val shutdownAction: (T) -> Unit,
) {
    private val pending = ConcurrentHashMap<String, MutableList<T>>()

    fun recordFailedCleanup(sessionId: String, controller: T) {
        pending.compute(sessionId) { _, existing ->
            val list = existing ?: mutableListOf()
            if (list.none { it === controller }) list.add(controller)
            list
        }
    }

    /**
     * 对 [sessionId] 挂起的旧虚拟屏逐个重试释放。
     * @return 全部清理成功（或无挂起项）返回 true；仍有旧屏未确认释放返回 false。
     */
    fun retryPending(sessionId: String): Boolean {
        val list = pending[sessionId] ?: return true
        val remaining = mutableListOf<T>()
        synchronized(list) {
            for (controller in list) {
                val ok = runCatching { shutdownAction(controller) }.onFailure { err ->
                    logger?.w("虚拟屏延迟回收重试仍失败 (session=$sessionId): ${err.message}")
                }.isSuccess
                if (!ok) {
                    remaining += controller
                } else {
                    logger?.i("虚拟屏延迟回收已确认释放 (session=$sessionId)")
                }
            }
            if (remaining.isEmpty()) {
                pending.remove(sessionId)
            } else {
                list.clear()
                list.addAll(remaining)
            }
        }
        return remaining.isEmpty()
    }

    fun pendingCount(sessionId: String? = null): Int =
        if (sessionId == null) pending.values.sumOf { it.size } else pending[sessionId]?.size ?: 0
}
