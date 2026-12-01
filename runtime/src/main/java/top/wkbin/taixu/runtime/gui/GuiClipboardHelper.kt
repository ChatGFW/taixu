package top.wkbin.taixu.runtime.gui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * GUI 自动输入的剪贴板隐私保护与回显脱敏辅助工具：
 * - 当目标控件为密码/验证码等敏感字段时，Android 13+ 自动标记 `EXTRA_IS_SENSITIVE`，
 *   屏蔽系统悬浮剪贴板预览与输入法历史记录；
 * - 在剪贴板粘贴完成后立即清空剪贴板，并在工具回执文本中用掩码替代明文。
 */
internal object GuiClipboardHelper {
    fun previewForResult(text: String, secret: Boolean): String =
        if (secret) GuiSafetyRules.SECRET_MASK else text

    fun writeClip(context: Context, text: String, secret: Boolean): Boolean = runOnMainThread {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("taixu-gui", text)
        if (secret && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = (clip.description.extras ?: PersistableBundle()).apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
    }

    fun clearClip(context: Context): Boolean = runOnMainThread {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    private fun runOnMainThread(action: () -> Unit): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(action).isSuccess
        }
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        Handler(Looper.getMainLooper()).post {
            try {
                action()
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(3, TimeUnit.SECONDS)) return false
        return error == null
    }
}
