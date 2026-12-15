package top.wkbin.taixu.mascot

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 桌面悬浮小玄猫结果提醒工具（净室移植自 dsh-Go `PetAlert`）：
 * 任务完成、报错或出现待审批动作时，在尊重系统勿扰模式与静音状态的前提下给出差异化波形震动。
 */
internal object XuanCatOverlayAlert {

    enum class Kind {
        DONE,
        APPROVAL,
        FAILED,
    }

    fun vibrate(context: Context, kind: Kind) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) return
        val ringer = context.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (ringer == AudioManager.RINGER_MODE_SILENT) return

        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        if (vibrator?.hasVibrator() != true) return

        val isFailure = kind == Kind.FAILED
        val timings = if (isFailure) {
            longArrayOf(0L, 90L, 80L, 90L, 80L, 120L)
        } else {
            longArrayOf(0L, 70L, 90L, 140L)
        }
        val amps = if (isFailure) {
            intArrayOf(0, 255, 0, 210, 0, 170)
        } else {
            intArrayOf(0, 200, 0, 255)
        }
        val effect = if (vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, amps, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(
                effect,
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION),
            )
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(
                effect,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
        }
    }
}
