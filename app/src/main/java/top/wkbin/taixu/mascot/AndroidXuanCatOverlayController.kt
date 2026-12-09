package top.wkbin.taixu.mascot

import android.content.Context
import android.content.Intent
import android.provider.Settings
import top.wkbin.taixu.core.common.mascot.XuanCatOverlayController

/** Android 平台悬浮小玄猫控制端实现：统一负责权限检查与服务启停。 */
class AndroidXuanCatOverlayController(
    context: Context,
) : XuanCatOverlayController {
    private val appContext = context.applicationContext

    override fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    override fun syncOverlay(enabled: Boolean) {
        if (!enabled || !canDrawOverlays()) {
            stopOverlay()
            return
        }
        runCatching {
            appContext.startService(Intent(appContext, XuanCatOverlayService::class.java))
        }
    }

    override fun stopOverlay() {
        runCatching {
            appContext.stopService(Intent(appContext, XuanCatOverlayService::class.java))
        }
    }

    override fun triggerPettingReaction() {
        if (!canDrawOverlays()) return
        runCatching {
            appContext.startService(
                Intent(appContext, XuanCatOverlayService::class.java).apply {
                    action = XuanCatOverlayService.ACTION_PET
                },
            )
        }
    }
}
