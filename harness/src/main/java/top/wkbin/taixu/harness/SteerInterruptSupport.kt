package top.wkbin.taixu.harness

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.wkbin.taixu.harness.session.SessionSteerHub

/**
 * 专用取消异常：表示当前流式模型请求被用户新到达的 STEER 插话主动打断，而非用户点击「停止」。
 */
internal class SteerInterruptCancellation : CancellationException("interrupted by steering message")

/**
 * 在子 Job 中运行可被新 STEER 插话打断的流式调用：
 * - 若由 [SteerInterruptCancellation] 引起且父协程仍存活，返回 `null`（交由调用方保留已显示正文并切换至消费插话）；
 * - 若由外部真正取消（用户点停止 / 作用域销毁），继续向外传播原 [CancellationException]。
 */
internal suspend fun <T : Any> runInterruptibleBySteer(
    steerHub: SessionSteerHub?,
    sessionId: String,
    block: suspend () -> T,
): T? {
    if (steerHub == null) return block()
    if (steerHub.isPending(sessionId)) return null
    val parentContext = currentCoroutineContext()
    val interruptedBySteer = AtomicBoolean(false)
    val completed = AtomicBoolean(false)
    var result: T? = null
    var failure: Throwable? = null
    coroutineScope {
        val childJob = launch {
            try {
                result = block()
                completed.set(true)
            } catch (cancel: CancellationException) {
                if (cancel.isSteerInterrupt() && parentContext.isActive) {
                    interruptedBySteer.set(true)
                } else {
                    throw cancel
                }
            } catch (t: Throwable) {
                // steer 取消关闭底层 socket 时常抛出 IOException，不视作网络错误传播。
                if (!(t is IOException && interruptedBySteer.get() && parentContext.isActive)) {
                    failure = t
                }
            }
        }
        val registration = steerHub.registerInterruptibleCall(sessionId) {
            if (completed.get()) return@registerInterruptibleCall
            interruptedBySteer.set(true)
            childJob.cancel(SteerInterruptCancellation())
        }
        try {
            childJob.join()
        } finally {
            registration.close()
        }
    }
    failure?.let { throw it }
    if (completed.get() && result != null) return result
    return if (interruptedBySteer.get() && parentContext[Job]?.isActive != false) null else result
}

internal fun Throwable.isSteerInterrupt(): Boolean {
    var cursor: Throwable? = this
    var depth = 0
    while (cursor != null && depth < 4) {
        if (cursor is SteerInterruptCancellation) return true
        cursor = cursor.cause
        depth++
    }
    return false
}
