package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.runtime.gui.HostGuiController
import top.wkbin.taixu.runtime.virtualdisplay.DisplayRoutingPolicy
import top.wkbin.taixu.runtime.virtualdisplay.DisplayTargetMode
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayGuard

private const val DEFAULT_SELF_PACKAGE = "top.wkbin.taixu"

/**
 * 主屏 GUI 路由与防抢屏守卫：
 * - 支持 `main_screen=true`（兼容旧契约）或 `display=main` 显式放行；
 * - 显式 `display=virtual` 且虚拟屏已禁用时拒绝静默回退主屏，返回 `DISPLAY_UNAVAILABLE`；
 * - 支持 `display=auto` 按 [DisplayRoutingPolicy] 判断：仅当目标属于系统/桌面/太墟自身或
 *   目标应用已在主屏前台时留在主屏，其余跨应用操作继续拦截并引导分身虚拟屏。
 */
internal fun refuseMainScreenSteal(
    args: JsonObject,
    action: String,
    virtualScreenEnabled: Boolean = true,
    foregroundPackage: String? = null,
    selfPackage: String? = DEFAULT_SELF_PACKAGE,
): Pair<Boolean, String>? {
    val displayRaw = args["display"]?.jsonPrimitive?.contentOrNull?.trim()
    val parsedMode = displayRaw?.takeIf { it.isNotEmpty() }?.let(DisplayTargetMode::parse)
    if (parsedMode == DisplayTargetMode.VIRTUAL && !virtualScreenEnabled) {
        return false to "[${VirtualDisplayGuard.ERROR_DISPLAY_UNAVAILABLE}] 虚拟屏已在设置中禁用，禁止静默回退主屏；请先开启虚拟屏，或显式传 display=\"main\"。"
    }
    if (!virtualScreenEnabled) return null
    val legacyAllow = args["main_screen"]?.jsonPrimitive?.content
        ?.equals("true", ignoreCase = true) == true
    if (legacyAllow) return null

    if (parsedMode != null) {
        val targetPkg = args["package"]?.jsonPrimitive?.contentOrNull?.trim()
        val decision = DisplayRoutingPolicy.decide(
            mode = parsedMode,
            virtualScreenEnabled = virtualScreenEnabled,
            targetPackage = targetPkg,
            foregroundPackage = foregroundPackage,
            selfPackage = selfPackage,
        )
        if (!decision.useVirtualDisplay) return null
    }

    return false to (
        "已拦截主屏 $action：它会抢走用户前台，打断太墟。" +
            "多步手机操作请改用 host(action=\"virtual_screen_task\", goal=\"一句可执行目标\", " +
            "ack=\"这就去做\", allow=[\"send\"|\"delete\"] 按需, package=\"…可选\")；" +
            "只有调用它分身才会动，不要描述点击步骤。" +
            "仅当用户明确要求操作真机当前界面，或目标已在主屏前台且传 display=\"auto\"/\"main\"（或 main_screen=true）时放行。"
        )
}

internal suspend fun checkMainScreenRoute(
    args: JsonObject,
    action: String,
    virtualScreenEnabled: Boolean,
    gui: HostGuiController?,
    selfPackage: String = DEFAULT_SELF_PACKAGE,
): Pair<Boolean, String>? {
    val displayRaw = args["display"]?.jsonPrimitive?.contentOrNull?.trim()
    val foregroundPkg = if (virtualScreenEnabled && displayRaw.equals("auto", ignoreCase = true)) {
        runCatching { gui?.observeScreen(onlyInteractive = true)?.getOrNull()?.packageName }.getOrNull()
    } else {
        null
    }
    return refuseMainScreenSteal(args, action, virtualScreenEnabled, foregroundPackage = foregroundPkg, selfPackage = selfPackage)
}
