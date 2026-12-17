package top.wkbin.taixu.runtime.virtualdisplay

/**
 * 虚拟屏硬守卫：当虚拟屏未就绪或已被销毁时直接失败并返回 `DISPLAY_UNAVAILABLE`，
 * 绝不静默回退到物理主屏（`displayId=0`），防止虚拟屏相对坐标误点用户真机屏幕。
 */
object VirtualDisplayGuard {
    const val ERROR_DISPLAY_UNAVAILABLE = "DISPLAY_UNAVAILABLE"

    fun requireLiveVirtualDisplay(
        displayId: Int?,
        serverReady: Boolean,
        sessionId: String,
    ): Result<Int> {
        if (displayId == null || displayId <= 0 || !serverReady) {
            return Result.failure(
                IllegalStateException(
                    "[$ERROR_DISPLAY_UNAVAILABLE] 虚拟屏未运行或已销毁" +
                        "（session=$sessionId, displayId=${displayId ?: "none"}, serverReady=$serverReady）。" +
                        "为防止相对坐标误触主屏，本次操作已中止且不会回退主屏；请先调用 virtual_screen_ensure 重建。",
                ),
            )
        }
        return Result.success(displayId)
    }

    fun requireLiveVirtualDisplay(
        coordinator: VirtualDisplayCoordinator,
        sessionId: String,
    ): Result<Int> = requireLiveVirtualDisplay(
        displayId = coordinator.getDisplayId(sessionId),
        serverReady = coordinator.isServerReady,
        sessionId = sessionId,
    )
}
