package top.wkbin.taixu.workflow

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.StateFlow
import top.wkbin.taixu.core.common.ActivityVisibilityState

/**
 * 进程级前后台与 Resumed 态追踪：底层委托 [ActivityVisibilityState] 使用引用集合判定，
 * 避免重复回调或销毁跳步导致状态卡死。
 */
class AppForegroundTracker {
    private val state = ActivityVisibilityState<Activity>()
    val inForeground: StateFlow<Boolean> = state.inForeground
    val hasResumedActivity: StateFlow<Boolean> = state.hasResumedActivity

    private var registered = false

    fun register(application: Application) {
        if (registered) return
        registered = true
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) = state.onStarted(activity)
                override fun onActivityStopped(activity: Activity) = state.onStopped(activity)
                override fun onActivityResumed(activity: Activity) = state.onResumed(activity)
                override fun onActivityPaused(activity: Activity) = state.onPaused(activity)
                override fun onActivityDestroyed(activity: Activity) = state.onDestroyed(activity)
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            },
        )
    }
}
