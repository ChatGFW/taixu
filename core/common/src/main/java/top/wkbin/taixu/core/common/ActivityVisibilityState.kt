package top.wkbin.taixu.core.common

import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 基于对象引用语义（[IdentityHashMap]）的进程前后台与 Resumed 态追踪器
 * （净室移植自 dsh-Go `AppVisibility`）。
 *
 * 相比简单整型计数：
 * - 同一 Activity 多次回调 `onStarted`/`onResumed` 不会重复计数导致后台态卡死；
 * - Activity 跳过 `onPaused`/`onStopped` 直接 `onDestroyed` 时自动清零遗留状态。
 */
class ActivityVisibilityState<T : Any> {
    private val lock = Any()
    private val started: MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
    private val resumed: MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())

    private val _inForeground = MutableStateFlow(false)
    val inForeground: StateFlow<Boolean> = _inForeground.asStateFlow()

    private val _hasResumedActivity = MutableStateFlow(false)
    val hasResumedActivity: StateFlow<Boolean> = _hasResumedActivity.asStateFlow()

    fun onStarted(token: T) {
        synchronized(lock) {
            started.add(token)
            syncLocked()
        }
    }

    fun onStopped(token: T) {
        synchronized(lock) {
            started.remove(token)
            syncLocked()
        }
    }

    fun onResumed(token: T) {
        synchronized(lock) {
            resumed.add(token)
            syncLocked()
        }
    }

    fun onPaused(token: T) {
        synchronized(lock) {
            resumed.remove(token)
            syncLocked()
        }
    }

    fun onDestroyed(token: T) {
        synchronized(lock) {
            started.remove(token)
            resumed.remove(token)
            syncLocked()
        }
    }

    fun startedCount(): Int = synchronized(lock) { started.size }

    fun resumedCount(): Int = synchronized(lock) { resumed.size }

    private fun syncLocked() {
        _inForeground.value = started.isNotEmpty()
        _hasResumedActivity.value = resumed.isNotEmpty()
    }
}
