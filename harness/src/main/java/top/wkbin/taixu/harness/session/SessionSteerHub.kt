package top.wkbin.taixu.harness.session

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select

/**
 * 协程级「有用户插话等待消费」信号（对照 Mika `SteerSignal` 适配）。
 * 退避等待、纯等待等可安全中止的操作经 [waitOrSteer] 包裹，插话到达即刻返回 null。
 */
class SteerSignal(val pending: StateFlow<Boolean>) : AbstractCoroutineContextElement(SteerSignal) {
    companion object Key : CoroutineContext.Key<SteerSignal>
}

/** 被用户新插话提前中断的工具/等待结果标识。 */
const val SKIPPED_FOR_NEW_MESSAGE = "skipped_for_new_message"

/**
 * 执行一段可被新插话安全中断的 [block]：若无 [SteerSignal] 则原样执行；
 * 若已有待处理插话或等待期间插话到达，立即取消 [block] 并返回 null。
 */
suspend fun <T : Any> waitOrSteer(block: suspend () -> T): T? {
    val pending = coroutineContext[SteerSignal]?.pending ?: return block()
    if (pending.value) return null
    return coroutineScope {
        val work = async { block() }
        val steer = async { pending.first { it } }
        select<T?> {
            work.onAwait { steer.cancel(); it }
            steer.onAwait { work.cancel(); null }
        }
    }
}

/**
 * 会话级即时插话信号中枢（进程内单例，线程安全）。
 * 维护各会话待消费 STEER 标志与当前可打断流式调用的取消回调。
 */
class SessionSteerHub {
    private val pendingSignals = ConcurrentHashMap<String, MutableStateFlow<Boolean>>()
    private val interruptCallbacks = ConcurrentHashMap<String, () -> Unit>()

    fun signalFor(sessionId: String): SteerSignal =
        SteerSignal(pendingSignals.getOrPut(sessionId) { MutableStateFlow(false) })

    fun isPending(sessionId: String): Boolean =
        pendingSignals[sessionId]?.value == true

    /** 标记新 STEER 到达，并立刻唤醒/中断当前会话的可打断请求。 */
    fun notifySteerArrived(sessionId: String) {
        if (sessionId.isBlank()) return
        pendingSignals.getOrPut(sessionId) { MutableStateFlow(false) }.value = true
        interruptCallbacks[sessionId]?.invoke()
    }

    /** STEER 队列消费完毕后复位标志。 */
    fun clearPending(sessionId: String) {
        pendingSignals[sessionId]?.value = false
    }

    /** 注册可被插话打断的回调（例如正在等待流式响应的子 Job），close() 时按引用安全解绑。 */
    fun registerInterruptibleCall(sessionId: String, onSteer: () -> Unit): AutoCloseable {
        if (sessionId.isBlank()) return AutoCloseable {}
        interruptCallbacks[sessionId] = onSteer
        if (isPending(sessionId)) onSteer()
        return AutoCloseable { interruptCallbacks.remove(sessionId, onSteer) }
    }

    /** 清理会话所有内存态信号与回调。 */
    fun clearSession(sessionId: String) {
        pendingSignals.remove(sessionId)
        interruptCallbacks.remove(sessionId)
    }
}
