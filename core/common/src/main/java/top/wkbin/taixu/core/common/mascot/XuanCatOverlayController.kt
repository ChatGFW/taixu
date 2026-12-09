package top.wkbin.taixu.core.common.mascot

/** 跨模块操控太墟·小玄猫全局悬浮窗（灵动岛 / 贴边桌宠）的端口。 */
interface XuanCatOverlayController {
    fun canDrawOverlays(): Boolean
    fun syncOverlay(enabled: Boolean)
    fun stopOverlay()
    fun triggerPettingReaction()
}
