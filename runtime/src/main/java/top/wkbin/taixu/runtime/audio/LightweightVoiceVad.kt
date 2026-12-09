package top.wkbin.taixu.runtime.audio

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import top.wkbin.taixu.core.datastore.VadSensitivity

data class VadConfig(
    val sampleRateHz: Int = 16_000,
    val frameSamples: Int = 320,
    val speechSnrThresholdDb: Double = 9.5,
    val minSpeechRmsDb: Double = -43.0,
    val minZcr: Double = 0.008,
    val maxZcr: Double = 0.38,
    val minSpeechBandRatio: Double = 0.30,
    val minSpeechFrames: Int = 4,
    val hangoverFrames: Int = 24,
    val preRollFrames: Int = 8,
    val maxUtteranceMs: Long = 30_000L,
) {
    val frameDurationMs: Long
        get() = (frameSamples * 1_000L) / sampleRateHz.coerceAtLeast(1)

    companion object {
        fun fromSensitivity(sensitivity: VadSensitivity): VadConfig = when (sensitivity) {
            VadSensitivity.SENSITIVE -> VadConfig(
                speechSnrThresholdDb = 6.5,
                minSpeechRmsDb = -48.0,
                hangoverFrames = 30,
            )
            VadSensitivity.BALANCED -> VadConfig(
                speechSnrThresholdDb = 9.5,
                minSpeechRmsDb = -43.0,
                hangoverFrames = 24,
            )
            VadSensitivity.STRICT -> VadConfig(
                speechSnrThresholdDb = 13.0,
                minSpeechRmsDb = -38.0,
                hangoverFrames = 18,
            )
        }
    }
}

enum class VadState {
    IDLE,
    TRIGGERING,
    SPEAKING,
    HANGOVER,
}

sealed interface VadEvent {
    data object None : VadEvent
    data object SpeechStart : VadEvent
    class SpeechEnd(
        val durationMs: Long,
        val pcmSamples: ShortArray,
    ) : VadEvent
}

data class VadFrameDecision(
    val state: VadState,
    val speechActive: Boolean,
    val levelDb: Double,
    val noiseFloorDb: Double,
    val zcr: Double,
    val speechBandRatio: Double,
    val event: VadEvent,
)

/**
 * 纯 Kotlin 轻量端侧语音活动检测器（零原生库 / 零模型权重）：
 * 1. 基于 16kHz / 20ms 帧计算 RMS dBFS、过零率（ZCR）与 300–3400Hz 语音频带能量比；
 * 2. 自适应底噪追踪（校准期快速收敛，静音期慢升快降，说话期冻结底噪）；
 * 3. 四态滞回状态机（IDLE -> TRIGGERING -> SPEAKING -> HANGOVER）+ preRoll 前导缓冲，
 *    既能抗瞬态点击噪声/高频白噪/低频哼声，又不切丢词首音节。
 */
class LightweightVoiceVad(
    private val config: VadConfig = VadConfig(),
) {
    private val dt = 1.0 / config.sampleRateHz.coerceAtLeast(1)
    private val hpAlpha = (1.0 / (2.0 * PI * 300.0)).let { rc -> rc / (rc + dt) }
    private val lpAlpha = (1.0 / (2.0 * PI * 3400.0)).let { rc -> dt / (rc + dt) }

    private var state: VadState = VadState.IDLE
    private var noiseFloorDb: Double = -62.0
    private var calibrationFrames: Int = 0
    private var triggerCount: Int = 0
    private var hangoverCount: Int = 0

    private var hpPrevX: Double = 0.0
    private var hpPrevY: Double = 0.0
    private var lpPrevY: Double = 0.0

    private val preRoll = ArrayDeque<ShortArray>()
    private val triggeringFrames = mutableListOf<ShortArray>()
    private val utteranceFrames = mutableListOf<ShortArray>()

    fun processFrame(samples: ShortArray): VadFrameDecision {
        if (samples.isEmpty()) {
            return VadFrameDecision(
                state = state,
                speechActive = state == VadState.SPEAKING || state == VadState.HANGOVER,
                levelDb = MIN_DB,
                noiseFloorDb = noiseFloorDb,
                zcr = 0.0,
                speechBandRatio = 0.0,
                event = VadEvent.None,
            )
        }

        val frameCopy = samples.copyOf()
        var sum = 0.0
        for (sample in frameCopy) sum += sample.toDouble()
        val mean = sum / frameCopy.size

        var acEnergy = 0.0
        var bandEnergy = 0.0
        var zeroCrossings = 0
        var prevCentered = frameCopy[0].toDouble() - mean

        for (index in frameCopy.indices) {
            val centered = frameCopy[index].toDouble() - mean
            acEnergy += centered * centered
            if (index > 0 && ((prevCentered >= 0.0 && centered < 0.0) || (prevCentered < 0.0 && centered >= 0.0))) {
                zeroCrossings++
            }
            prevCentered = centered

            val hp = hpAlpha * (hpPrevY + centered - hpPrevX)
            hpPrevX = centered
            hpPrevY = hp
            val bp = lpPrevY + lpAlpha * (hp - lpPrevY)
            lpPrevY = bp
            bandEnergy += bp * bp
        }

        val rms = sqrt(acEnergy / frameCopy.size)
        val levelDb = if (rms <= 1e-6) MIN_DB else max(MIN_DB, 20.0 * log10(rms / 32768.0))
        val zcr = if (frameCopy.size <= 1) 0.0 else zeroCrossings.toDouble() / (frameCopy.size - 1)
        val bandRatio = if (acEnergy <= 1e-3) 0.0 else (bandEnergy / acEnergy).coerceIn(0.0, 1.0)

        val aboveFloor = levelDb >= (noiseFloorDb + config.speechSnrThresholdDb)
        val aboveMinLevel = levelDb >= config.minSpeechRmsDb
        val zcrOk = zcr in config.minZcr..config.maxZcr
        val bandOk = bandRatio >= config.minSpeechBandRatio
        val voicedFrame = aboveFloor && aboveMinLevel && zcrOk && bandOk

        var emitted: VadEvent = VadEvent.None
        when (state) {
            VadState.IDLE -> {
                updateNoiseFloor(levelDb, voicedFrame)
                if (voicedFrame) {
                    triggeringFrames.clear()
                    triggeringFrames.add(frameCopy)
                    triggerCount = 1
                    if (triggerCount >= config.minSpeechFrames) {
                        emitted = startUtterance()
                    } else {
                        state = VadState.TRIGGERING
                    }
                } else {
                    pushPreRoll(frameCopy)
                }
            }
            VadState.TRIGGERING -> {
                if (voicedFrame) {
                    triggeringFrames.add(frameCopy)
                    triggerCount++
                    if (triggerCount >= config.minSpeechFrames) {
                        emitted = startUtterance()
                    }
                } else {
                    triggeringFrames.forEach(::pushPreRoll)
                    triggeringFrames.clear()
                    pushPreRoll(frameCopy)
                    triggerCount = 0
                    state = VadState.IDLE
                    updateNoiseFloor(levelDb, voiced = false)
                }
            }
            VadState.SPEAKING -> {
                utteranceFrames.add(frameCopy)
                if (utteranceDurationMs() >= config.maxUtteranceMs) {
                    emitted = finishUtterance()
                } else if (!voicedFrame) {
                    hangoverCount = 1
                    state = if (config.hangoverFrames <= 1) {
                        emitted = finishUtterance()
                        VadState.IDLE
                    } else {
                        VadState.HANGOVER
                    }
                }
            }
            VadState.HANGOVER -> {
                utteranceFrames.add(frameCopy)
                if (utteranceDurationMs() >= config.maxUtteranceMs) {
                    emitted = finishUtterance()
                } else if (voicedFrame) {
                    hangoverCount = 0
                    state = VadState.SPEAKING
                } else {
                    hangoverCount++
                    if (hangoverCount >= config.hangoverFrames) {
                        emitted = finishUtterance()
                    }
                }
            }
        }

        return VadFrameDecision(
            state = state,
            speechActive = state == VadState.SPEAKING || state == VadState.HANGOVER,
            levelDb = levelDb,
            noiseFloorDb = noiseFloorDb,
            zcr = zcr,
            speechBandRatio = bandRatio,
            event = emitted,
        )
    }

    fun flush(): VadEvent.SpeechEnd? {
        if (state != VadState.SPEAKING && state != VadState.HANGOVER) {
            triggeringFrames.clear()
            triggerCount = 0
            state = VadState.IDLE
            return null
        }
        return finishUtterance()
    }

    fun reset() {
        state = VadState.IDLE
        noiseFloorDb = -62.0
        calibrationFrames = 0
        triggerCount = 0
        hangoverCount = 0
        hpPrevX = 0.0
        hpPrevY = 0.0
        lpPrevY = 0.0
        preRoll.clear()
        triggeringFrames.clear()
        utteranceFrames.clear()
    }

    private fun startUtterance(): VadEvent {
        utteranceFrames.clear()
        preRoll.forEach { utteranceFrames.add(it) }
        preRoll.clear()
        utteranceFrames.addAll(triggeringFrames)
        triggeringFrames.clear()
        triggerCount = 0
        hangoverCount = 0
        state = VadState.SPEAKING
        return VadEvent.SpeechStart
    }

    private fun finishUtterance(): VadEvent.SpeechEnd {
        val pcm = concatFrames(utteranceFrames)
        val durationMs = (pcm.size * 1_000L) / config.sampleRateHz.coerceAtLeast(1)
        utteranceFrames.clear()
        triggeringFrames.clear()
        triggerCount = 0
        hangoverCount = 0
        state = VadState.IDLE
        return VadEvent.SpeechEnd(durationMs = durationMs, pcmSamples = pcm)
    }

    private fun utteranceDurationMs(): Long {
        val totalSamples = utteranceFrames.sumOf { it.size.toLong() }
        return (totalSamples * 1_000L) / config.sampleRateHz.coerceAtLeast(1)
    }

    private fun pushPreRoll(frame: ShortArray) {
        if (config.preRollFrames <= 0) return
        while (preRoll.size >= config.preRollFrames) {
            preRoll.removeFirst()
        }
        preRoll.addLast(frame)
    }

    private fun updateNoiseFloor(levelDb: Double, voiced: Boolean) {
        if (calibrationFrames < CALIBRATION_FRAMES) {
            calibrationFrames++
            val alpha = 1.0 / calibrationFrames
            noiseFloorDb = (noiseFloorDb * (1.0 - alpha) + levelDb * alpha).coerceIn(MIN_DB, -22.0)
            return
        }
        if (voiced) return
        val alpha = if (levelDb < noiseFloorDb) 0.14 else 0.025
        noiseFloorDb = (noiseFloorDb * (1.0 - alpha) + levelDb * alpha).coerceIn(MIN_DB, -22.0)
    }

    private fun concatFrames(frames: List<ShortArray>): ShortArray {
        val total = frames.sumOf { it.size }
        val result = ShortArray(total)
        var offset = 0
        for (frame in frames) {
            frame.copyInto(result, destinationOffset = offset)
            offset += frame.size
        }
        return result
    }

    private companion object {
        const val MIN_DB = -96.0
        const val CALIBRATION_FRAMES = 5
    }
}
