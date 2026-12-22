package top.wkbin.taixu.runtime.virtualdisplay

/**
 * 虚拟屏窗口模式、防 Letterbox 黑边方向同步与 Android 16 熄屏焦点保护策略
 * （对照 Mika `DisplayOrientation` 与熄屏焦点策略适配）。
 *
 * 硬性安全约束：所有窗口/旋转命令均拒绝 `displayId <= 0`，绝不改动用户主屏。
 */
object VirtualDisplayOrientationSync {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    /** AOSP `WindowConfiguration.WINDOWING_MODE_FULLSCREEN`。 */
    const val WINDOWING_MODE_FULLSCREEN = 1

    /**
     * 根据应用窗口与虚拟屏宽高比判断目标旋转角度：
     * - 竖屏上出现横屏应用（Letterbox 黑边）时返回 [ROTATION_90]；
     * - 横屏上出现竖屏应用时返回 [ROTATION_0]；
     * - 方向一致或尺寸无效时返回 null（无需旋转）。
     */
    fun computeTargetRotation(
        appWidth: Int,
        appHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): Int? {
        if (appWidth <= 0 || appHeight <= 0 || displayWidth <= 0 || displayHeight <= 0) return null
        val appLandscape = appWidth > appHeight
        val displayLandscape = displayWidth > displayHeight
        if (appLandscape == displayLandscape) return null
        return if (appLandscape) ROTATION_90 else ROTATION_0
    }

    /**
     * 将虚拟屏设为全屏窗口模式（避免部分 ROM 默认以 freeform 小窗启动）；主屏与非法 displayId 拒绝。
     *
     * AOSP `WindowManagerShellCommand` 语法为 `wm set-display-windowing-mode [-d DISPLAY_ID] [mode_id]`：
     * 严禁省略 `-d`，否则命令会默认作用于主屏 `displayId=0` 并把第一个位置参数误解析为 `mode_id`
     * （例如 `displayId=5` 会将主屏误切到 `WINDOWING_MODE_FREEFORM`）。
     */
    fun fullscreenModeCommand(displayId: Int): String? {
        if (displayId <= 0) return null
        return "wm set-display-windowing-mode -d $displayId $WINDOWING_MODE_FULLSCREEN"
    }

    /** 锁定指定虚拟屏旋转方向（0/1/2/3）；主屏或非法角度拒绝。 */
    fun lockRotationCommand(displayId: Int, rotation: Int): String? {
        if (displayId <= 0 || rotation !in 0..3) return null
        return "wm user-rotation -d $displayId lock $rotation"
    }

    /** 解除指定虚拟屏旋转方向锁定；主屏拒绝。 */
    fun unlockRotationCommand(displayId: Int): String? {
        if (displayId <= 0) return null
        return "wm user-rotation -d $displayId free"
    }

    /**
     * Android 16（API 36+）起主屏熄灭后顶层焦点窗口为空会导致系统暂停更新所有屏的无障碍窗口树，
     * 需启用临时熄屏焦点保活策略。
     */
    fun needsScreenOffFocusWorkaround(sdkInt: Int, isMainScreenInteractive: Boolean): Boolean =
        sdkInt >= 36 && !isMainScreenInteractive
}
