package top.wkbin.taixu.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import top.wkbin.taixu.MainActivity
import top.wkbin.taixu.R

/**
 * 系统下拉控制中心快捷磁贴（「新对话」）：一键拉起太墟并打开新建会话入口。
 * 作为瞬时触发动作而非持续开关，始终保持 [Tile.STATE_INACTIVE] 状态。
 */
class QuickNewChatTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        tile.label = getString(R.string.taixu_tile_new_chat_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = applicationInfo.loadLabel(packageManager)
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { launchNewChat() } else launchNewChat()
    }

    private fun launchNewChat() {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_NEW_CHAT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        REQUEST_CODE_NEW_CHAT,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    companion object {
        const val ACTION_NEW_CHAT = "top.wkbin.taixu.action.QUICK_NEW_CHAT"
        private const val REQUEST_CODE_NEW_CHAT = 4102
    }
}
