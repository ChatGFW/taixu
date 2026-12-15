package top.wkbin.taixu.core.model

/**
 * 精简模式配置（按需收起用不上的模块入口，不删除已有数据与偏好）。
 */
data class SlimModeConfig(
    val hideBots: Boolean = false,
    val hideWorkspace: Boolean = false,
    val hideBrowser: Boolean = false,
    val hideXuanCat: Boolean = false,
) {
    val hiddenCount: Int
        get() = listOf(hideBots, hideWorkspace, hideBrowser, hideXuanCat).count { it }

    val anyHidden: Boolean
        get() = hiddenCount > 0
}
