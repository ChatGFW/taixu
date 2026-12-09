package top.wkbin.taixu.runtime.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.datastore.VadSensitivity

data class VoiceVadSnapshot(
    val running: Boolean = false,
    val speaking: Boolean = false,
    val levelDb: Double = -96.0,
    val noiseFloorDb: Double = -62.0,
    val utteranceCount: Int = 0,
    val lastUtteranceMs: Long = 0L,
    val lastError: String? = null,
)

/**
 * 轻量端侧麦克风采集与 VAD 控制器：
 * - 严格按需启停 `AudioRecord`（仅在用户开启设置测试或 TTS 说话打断期间短暂采集）；
 * - 启动前显式校验 `RECORD_AUDIO` 运行时权限，绝不抛出权限异常或静默泄漏录音句柄；
 * - 全链路不持久化任何原始音频，仅实时产出 VAD 状态与回调。
 */
class VoiceCaptureController(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningFlag = AtomicBoolean(false)
    private var captureJob: Job? = null

    private val _snapshot = MutableStateFlow(VoiceVadSnapshot())
    val snapshot: StateFlow<VoiceVadSnapshot> = _snapshot.asStateFlow()

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(
        sensitivity: VadSensitivity = VadSensitivity.BALANCED,
        onSpeechStart: () -> Unit = {},
        onUtteranceEnd: (durationMs: Long, pcmSamples: ShortArray) -> Unit = { _, _ -> },
    ): Boolean {
        if (runningFlag.get()) return true
        if (!hasRecordPermission()) {
            _snapshot.value = _snapshot.value.copy(
                running = false,
                speaking = false,
                lastError = "未授予麦克风（RECORD_AUDIO）权限",
            )
            return false
        }

        val config = VadConfig.fromSensitivity(sensitivity)
        val minBufBytes = AudioRecord.getMinBufferSize(
            config.sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
            _snapshot.value = _snapshot.value.copy(
                running = false,
                lastError = "当前设备不支持 16kHz 单声道录音",
            )
            return false
        }

        val frameBytes = config.frameSamples * 2
        val bufferBytes = maxOf(minBufBytes, frameBytes * 8)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                config.sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrElse { err ->
            _snapshot.value = _snapshot.value.copy(
                running = false,
                lastError = "创建录音器失败：${err.message ?: err::class.simpleName}",
            )
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            _snapshot.value = _snapshot.value.copy(
                running = false,
                lastError = "AudioRecord 初始化未就绪",
            )
            return false
        }

        runningFlag.set(true)
        _snapshot.value = VoiceVadSnapshot(running = true, lastError = null)

        val vad = LightweightVoiceVad(config)
        captureJob = scope.launch {
            val frame = ShortArray(config.frameSamples)
            var count = 0
            var lastDuration = 0L
            try {
                recorder.startRecording()
                while (isActive && runningFlag.get()) {
                    val read = recorder.read(frame, 0, frame.size)
                    if (read < 0) {
                        _snapshot.value = _snapshot.value.copy(
                            running = false,
                            speaking = false,
                            lastError = "录音读取返回错误码 $read",
                        )
                        break
                    }
                    if (read == 0) continue
                    val slice = if (read == frame.size) frame else frame.copyOf(read)
                    val decision = vad.processFrame(slice)
                    when (val ev = decision.event) {
                        VadEvent.SpeechStart -> onSpeechStart()
                        is VadEvent.SpeechEnd -> {
                            count++
                            lastDuration = ev.durationMs
                            onUtteranceEnd(ev.durationMs, ev.pcmSamples)
                        }
                        VadEvent.None -> Unit
                    }
                    _snapshot.value = VoiceVadSnapshot(
                        running = true,
                        speaking = decision.speechActive,
                        levelDb = decision.levelDb,
                        noiseFloorDb = decision.noiseFloorDb,
                        utteranceCount = count,
                        lastUtteranceMs = lastDuration,
                        lastError = null,
                    )
                }
                vad.flush()?.let { tail ->
                    count++
                    lastDuration = tail.durationMs
                    onUtteranceEnd(tail.durationMs, tail.pcmSamples)
                }
            } catch (t: Throwable) {
                if (runningFlag.get()) {
                    _snapshot.value = _snapshot.value.copy(
                        running = false,
                        speaking = false,
                        lastError = t.message ?: t::class.simpleName,
                    )
                }
            } finally {
                runningFlag.set(false)
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                _snapshot.value = _snapshot.value.copy(
                    running = false,
                    speaking = false,
                    utteranceCount = count,
                    lastUtteranceMs = lastDuration,
                )
            }
        }
        return true
    }

    @Synchronized
    fun stop() {
        runningFlag.set(false)
        val job = captureJob
        captureJob = null
        if (job != null) {
            scope.launch { runCatching { job.cancelAndJoin() } }
        }
        _snapshot.value = _snapshot.value.copy(running = false, speaking = false)
    }
}
