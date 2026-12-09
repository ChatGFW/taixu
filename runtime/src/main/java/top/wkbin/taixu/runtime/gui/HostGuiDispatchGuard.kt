package top.wkbin.taixu.runtime.gui

/**
 * 动作派发前界面一致性守卫：
 * - 若界面坐标修订号与观测时一致，零开销放行原坐标；
 * - 若窗口发生切换或界面状态变化，强制刷新观测并调用 [GuiTargetMatcher] 复核：
 *   小幅位移则修正坐标放行，被弹窗替换或目标消失则拦截派发。
 */
object HostGuiDispatchGuard {

    sealed interface DispatchDecision {
        data class Click(
            val x: Int,
            val y: Int,
            val drifted: Boolean,
        ) : DispatchDecision

        data class Refused(
            val message: String,
        ) : DispatchDecision
    }

    suspend fun resolveBeforeClick(
        expected: GuiTargetMatcher.Identity,
        observedRevision: Long,
        currentRevision: Long,
        reObserve: suspend () -> Result<ScreenObservation>,
        maxDriftPx: Int = DEFAULT_MAX_DRIFT_PX,
    ): DispatchDecision {
        if (currentRevision == observedRevision) {
            return DispatchDecision.Click(
                x = expected.centerX,
                y = expected.centerY,
                drifted = false,
            )
        }
        val freshObs = reObserve().getOrElse { err ->
            return DispatchDecision.Refused("操作前复检屏幕失败：${err.message ?: "unknown"}")
        }
        return when (val matched = GuiTargetMatcher.resolve(expected, freshObs, maxDriftPx = maxDriftPx)) {
            is GuiTargetMatcher.Result.Matched -> DispatchDecision.Click(
                x = matched.resolvedX,
                y = matched.resolvedY,
                drifted = matched.drifted,
            )

            is GuiTargetMatcher.Result.Replaced,
            GuiTargetMatcher.Result.Gone,
            -> DispatchDecision.Refused(GuiTargetMatcher.refusalMessage(matched))
        }
    }

    suspend fun verifyAndClick(
        gui: HostGuiController,
        targetNode: GuiNode,
        packageFallback: String,
        observedRevision: Long,
        maxDriftPx: Int = DEFAULT_MAX_DRIFT_PX,
    ): Result<String> {
        val expected = GuiTargetMatcher.fromNode(targetNode, packageFallback = packageFallback)
        val decision = resolveBeforeClick(
            expected = expected,
            observedRevision = observedRevision,
            currentRevision = gui.uiCoordinateRevision(),
            reObserve = { gui.observeScreen(onlyInteractive = true) },
            maxDriftPx = maxDriftPx,
        )
        return when (decision) {
            is DispatchDecision.Click -> {
                gui.click(decision.x, decision.y).map { result ->
                    if (decision.drifted) {
                        "$result（已按最新界面微调坐标 (${decision.x},${decision.y})）"
                    } else {
                        result
                    }
                }
            }

            is DispatchDecision.Refused -> Result.failure(IllegalStateException(decision.message))
        }
    }

    private const val DEFAULT_MAX_DRIFT_PX = 120
}
