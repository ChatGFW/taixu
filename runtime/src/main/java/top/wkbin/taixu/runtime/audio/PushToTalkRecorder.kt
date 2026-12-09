package top.wkbin.taixu.runtime.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 按住说话单次短录音器（16 kHz / Mono / PCM 16-bit -> WAV）：
 * - 内存上限 60 秒（约 1.9 MB PCM），不写临时音频文件；
 * - 录音不足 250 ms 返回 null，避免误触浪费接口调用。
 */
class PushToTalkRecorder(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recording = AtomicBoolean(false)
    private var job: Job? = null
    private var samplesOut: ByteArrayOutputStream? = null
    private var recorderRef: AudioRecord? = null

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(): Boolean {
        if (recording.get()) return true
        if (!hasRecordPermission()) return false

        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
            return false
        }

        val bufferBytes = maxOf(minBufBytes, SAMPLE_RATE_HZ / 5 * 2)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrNull() ?: return false

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            return false
        }

        val buffer = ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 4)
        samplesOut = buffer
        recorderRef = recorder
        recording.set(true)

        job = scope.launch {
            val chunk = ShortArray(FRAME_SAMPLES)
            try {
                recorder.startRecording()
                while (isActive && recording.get() && buffer.size() < MAX_PCM_BYTES) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read <= 0) break
                    for (i in 0 until read) {
                        val s = chunk[i].toInt()
                        buffer.write(s and 0xFF)
                        buffer.write((s shr 8) and 0xFF)
                    }
                }
            } finally {
                recording.set(false)
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                recorderRef = null
            }
        }
        return true
    }

    suspend fun stopToWav(): ByteArray? = withContext(Dispatchers.IO) {
        recording.set(false)
        val runningJob = synchronized(this@PushToTalkRecorder) {
            val j = job
            job = null
            j
        }
        runningJob?.join()
        val raw = synchronized(this@PushToTalkRecorder) {
            val bytes = samplesOut?.toByteArray()
            samplesOut = null
            bytes
        } ?: return@withContext null

        if (raw.size < MIN_PCM_BYTES) return@withContext null
        val shorts = ShortArray(raw.size / 2) { idx ->
            val lo = raw[idx * 2].toInt() and 0xFF
            val hi = raw[idx * 2 + 1].toInt() shl 8
            (lo or hi).toShort()
        }
        PcmWavEncoder.encodeMono16Bit(shorts, SAMPLE_RATE_HZ)
    }

    @Synchronized
    fun cancel() {
        recording.set(false)
        val j = job
        job = null
        samplesOut = null
        runCatching { recorderRef?.stop() }
        if (j != null) {
            scope.launch { runCatching { j.join() } }
        }
    }

    fun release() {
        recording.set(false)
        runCatching { recorderRef?.stop() }
        runCatching { recorderRef?.release() }
        recorderRef = null
        runBlocking { runCatching { job?.join() } }
        job = null
        samplesOut = null
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320
        const val MIN_PCM_BYTES = SAMPLE_RATE_HZ / 4 * 2 // >= 250 ms
        const val MAX_PCM_BYTES = SAMPLE_RATE_HZ * 60 * 2 // <= 60 s
    }
}
