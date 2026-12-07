package top.wkbin.taixu.runtime.virtualdisplay

import android.content.Context

/**
 * 空 VirtualDisplay 合成纯黑时的保底包。
 * 注意：绝不拉起任何系统桌面（`SecondaryDisplayLauncher` / `com.android.launcher` / `com.miui.home` 等），
 * 否则与主屏共用 `launcher.db` 会重置用户主屏布局与文件夹；统一走 `com.android.settings` 保底。
 */
internal fun resolveVirtualDisplayWarmPackages(
    @Suppress("UNUSED_PARAMETER") context: Context,
): List<String> = listOf("com.android.settings")
