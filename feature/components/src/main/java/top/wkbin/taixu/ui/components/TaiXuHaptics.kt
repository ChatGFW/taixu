package top.wkbin.taixu.ui.components

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.SoundEffectConstants
import java.util.concurrent.ConcurrentHashMap

/** Android 硬件震动马达能力档位（净室移植自 dsh-Go `FeelPlugin` 马达探测模型）。 */
enum class HapticMotorTier(val label: String, val supportsFineBeats: Boolean) {
    COMPOSED("线性马达（原语合成）", supportsFineBeats = true),
    TUNED("线性马达（系统调校）", supportsFineBeats = true),
    AMPLITUDE("振幅马达（已自动关闭细碎连震）", supportsFineBeats = false),
    BASIC("转子马达（已自动关闭细碎连震）", supportsFineBeats = false),
}

internal fun shouldEmitDetent(
    tier: HapticMotorTier,
    nowMs: Long,
    lastDetentMs: Long,
    minIntervalMs: Long = 35L,
): Boolean {
    if (!tier.supportsFineBeats) return false
    if (lastDetentMs <= 0L) return true
    return nowMs - lastDetentMs >= minIntervalMs
}

internal fun shouldEmitFinished(
    onceKey: String?,
    nowMs: Long,
    lastFiredByKey: Map<String, Long>,
    dedupWindowMs: Long = 5_000L,
): Boolean {
    val normalized = onceKey?.trim().orEmpty()
    if (normalized.isEmpty()) return true
    val previous = lastFiredByKey[normalized] ?: return true
    return nowMs - previous >= dedupWindowMs
}

internal fun classifyVibratorTier(
    sdkInt: Int,
    hasComposedPrimitives: Boolean,
    hasTunedEffects: Boolean,
    hasAmplitudeControl: Boolean,
): HapticMotorTier = when {
    sdkInt >= Build.VERSION_CODES.S && hasComposedPrimitives -> HapticMotorTier.COMPOSED
    sdkInt >= Build.VERSION_CODES.R && hasTunedEffects -> HapticMotorTier.TUNED
    hasAmplitudeControl -> HapticMotorTier.AMPLITUDE
    else -> HapticMotorTier.BASIC
}

/**
 * 统一触感反馈引擎：按探测到的马达档位自动裁剪细碎震动，并对滑块刻度做 35ms 节流。
 */
object TaiXuHaptics {

    @Volatile
    private var cachedTier: HapticMotorTier? = null
    @Volatile
    private var lastDetentMs: Long = 0L
    private val lastFinishedByKey = ConcurrentHashMap<String, Long>()

    fun detectTier(context: Context): HapticMotorTier {
        cachedTier?.let { return it }
        val vibrator = resolveVibrator(context)
        val tier = if (vibrator == null || !vibrator.hasVibrator()) {
            HapticMotorTier.BASIC
        } else {
            val composed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val res = vibrator.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                )
                res.all { it }
            } else {
                false
            }
            val tuned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val res = vibrator.areEffectsSupported(
                    VibrationEffect.EFFECT_TICK,
                    VibrationEffect.EFFECT_CLICK,
                )
                res.all { it == Vibrator.VIBRATION_EFFECT_SUPPORT_YES }
            } else {
                false
            }
            classifyVibratorTier(
                sdkInt = Build.VERSION.SDK_INT,
                hasComposedPrimitives = composed,
                hasTunedEffects = tuned,
                hasAmplitudeControl = vibrator.hasAmplitudeControl(),
            )
        }
        cachedTier = tier
        return tier
    }

    fun tap(context: Context) {
        emitPredefinedOrPulse(context, VibrationEffect.EFFECT_CLICK, pulseMs = 14L, amplitude = 160)
    }

    fun toggle(context: Context) {
        emitPredefinedOrPulse(context, VibrationEffect.EFFECT_TICK, pulseMs = 12L, amplitude = 140)
    }

    fun press(context: Context) {
        emitPredefinedOrPulse(context, VibrationEffect.EFFECT_HEAVY_CLICK, pulseMs = 24L, amplitude = 220)
    }

    fun detent(context: Context) {
        val tier = detectTier(context)
        val now = SystemClock.uptimeMillis()
        if (!shouldEmitDetent(tier, now, lastDetentMs)) return
        lastDetentMs = now
        val vibrator = usableVibrator(context) ?: return
        val effect = when {
            tier == HapticMotorTier.COMPOSED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f)
                    .compose()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            else -> VibrationEffect.createOneShot(8L, 110)
        }
        playTouchEffect(vibrator, effect)
    }

    fun threshold(context: Context) {
        emitPredefinedOrPulse(context, VibrationEffect.EFFECT_DOUBLE_CLICK, pulseMs = 20L, amplitude = 200)
    }

    fun success(context: Context) {
        val vibrator = usableVibrator(context) ?: return
        val tier = detectTier(context)
        val effect = if (tier == HapticMotorTier.COMPOSED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.90f, 55)
                .compose()
        } else {
            VibrationEffect.createWaveform(longArrayOf(0L, 18L, 50L, 28L), intArrayOf(0, 140, 0, 220), -1)
        }
        playTouchEffect(vibrator, effect)
    }

    /** 完成反馈：在 5s 去重窗口内合并重复触发，并叠加轻微系统完成音与双重触感。 */
    fun finished(context: Context, onceKey: String? = null) {
        val now = SystemClock.uptimeMillis()
        val key = onceKey?.trim().orEmpty()
        if (!shouldEmitFinished(key, now, lastFinishedByKey)) return
        if (key.isNotEmpty()) {
            if (lastFinishedByKey.size > 32) {
                lastFinishedByKey.entries.removeIf { now - it.value >= 10_000L }
            }
            lastFinishedByKey[key] = now
        }
        success(context)
        playCompletionChime(context)
    }

    private fun playCompletionChime(context: Context) {
        runCatching {
            val audio = context.getSystemService(AudioManager::class.java) ?: return
            if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
            val soundEnabled = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SOUND_EFFECTS_ENABLED,
                1,
            ) != 0
            if (soundEnabled) {
                audio.playSoundEffect(SoundEffectConstants.CLICK, 0.45f)
            }
        }
    }

    private fun emitPredefinedOrPulse(
        context: Context,
        predefinedEffectId: Int,
        pulseMs: Long,
        amplitude: Int,
    ) {
        val vibrator = usableVibrator(context) ?: return
        val tier = detectTier(context)
        val effect = if (tier == HapticMotorTier.TUNED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(predefinedEffectId)
        } else if (vibrator.hasAmplitudeControl()) {
            VibrationEffect.createOneShot(pulseMs, amplitude)
        } else {
            VibrationEffect.createOneShot(pulseMs, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        playTouchEffect(vibrator, effect)
    }

    private fun usableVibrator(context: Context): Vibrator? {
        val ringer = context.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (ringer == AudioManager.RINGER_MODE_SILENT) return null
        val touchEnabled = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        }.getOrDefault(true)
        if (!touchEnabled) return null
        return resolveVibrator(context)?.takeIf { it.hasVibrator() }
    }

    private fun resolveVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private fun playTouchEffect(vibrator: Vibrator, effect: VibrationEffect) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH),
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect)
            }
        }
    }
}
