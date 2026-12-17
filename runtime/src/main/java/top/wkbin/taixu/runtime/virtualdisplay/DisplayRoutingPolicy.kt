package top.wkbin.taixu.runtime.virtualdisplay

/** 显示路由模式：`auto` 根据目标与前台上下文自动决策，`main` 强制主屏，`virtual` 强制虚拟屏。 */
enum class DisplayTargetMode {
    AUTO,
    MAIN,
    VIRTUAL,
    ;

    companion object {
        fun parse(raw: String?): DisplayTargetMode = when (raw?.trim()?.lowercase()) {
            "main", "physical" -> MAIN
            "virtual", "vd", "twin" -> VIRTUAL
            else -> AUTO
        }
    }
}

data class DisplayRouteDecision(
    val useVirtualDisplay: Boolean,
    val reason: String,
    val blocked: Boolean = false,
)

/**
 * 虚拟屏与主屏智能路由策略（借鉴 Eta `CanvasRoutingPolicy`）：
 * - 虚拟屏全局禁用，或显式 `display=main` 时留在主屏；
 * - 显式 `display=virtual` 时强制使用虚拟屏；
 * - `display=auto` 时：若目标为系统桌面 / SystemUI / 太墟自身，或目标应用已在主屏前台运行，
 *   则直接在主屏操作，避免无意义拉起双屏或把应用从用户当前屏幕切走；其余跨应用操作进入后台虚拟屏。
 */
object DisplayRoutingPolicy {
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    fun decide(
        mode: DisplayTargetMode,
        virtualScreenEnabled: Boolean,
        targetPackage: String?,
        foregroundPackage: String?,
        selfPackage: String? = null,
    ): DisplayRouteDecision {
        if (mode == DisplayTargetMode.VIRTUAL) {
            return if (!virtualScreenEnabled) {
                DisplayRouteDecision(useVirtualDisplay = true, reason = "虚拟屏功能未开启，禁止静默回退主屏", blocked = true)
            } else {
                DisplayRouteDecision(useVirtualDisplay = true, reason = "显式指定虚拟屏 (display=virtual)")
            }
        }
        if (!virtualScreenEnabled) {
            return DisplayRouteDecision(useVirtualDisplay = false, reason = "虚拟屏功能未开启，操作主屏")
        }
        if (mode == DisplayTargetMode.MAIN) {
            return DisplayRouteDecision(useVirtualDisplay = false, reason = "显式指定主屏 (display=main)")
        }
        val target = targetPackage?.trim().orEmpty()
        val foreground = foregroundPackage?.trim().orEmpty()
        val self = selfPackage?.trim().orEmpty()
        return when {
            isSystemOrLauncher(target, self) ->
                DisplayRouteDecision(useVirtualDisplay = false, reason = "目标属于宿主/桌面/SystemUI ($target)，留在主屏")
            target.isNotEmpty() && foreground.isNotEmpty() && target == foreground && target != self ->
                DisplayRouteDecision(useVirtualDisplay = false, reason = "目标应用 $target 已在主屏前台，直接原位操作")
            target.isEmpty() && foreground.isNotEmpty() && foreground != self ->
                DisplayRouteDecision(useVirtualDisplay = false, reason = "未指定新包名且用户当前位于 $foreground，保持当前屏幕")
            else ->
                DisplayRouteDecision(useVirtualDisplay = true, reason = "跨应用自动路由至后台虚拟屏，避免打断当前前台")
        }
    }

    internal fun isSystemOrLauncher(pkg: String, selfPackage: String): Boolean {
        if (pkg.isEmpty()) return false
        return (selfPackage.isNotEmpty() && pkg == selfPackage) ||
            pkg == SYSTEM_UI_PACKAGE ||
            pkg.contains("launcher", ignoreCase = true)
    }
}
