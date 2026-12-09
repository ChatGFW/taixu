package top.wkbin.taixu.runtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 活体任务后台静音防断网保活策略（净室移植自 dsh-Go `AndroidBackgroundProtection` / `SilentBackgroundAudio`）：
 * 仅当用户显式开启开关 + 进程持有活跃任务算力租约 + App 退居后台时播放零音量循环轨道，
 * 切回前台或所有任务租约释放后立即销毁 `AudioTrack`，绝不在空闲期常驻占用音频通道。
 */
object BackgroundAudioPolicy {
    fun shouldPlay(
        enabled: Boolean,
        hasActiveLease: Boolean,
        appInForeground: Boolean,
    ): Boolean = enabled && hasActiveLease && !appInForeground
}

internal interface SilentAudioBackend {
    val isPlaying: Boolean
    fun start(): Boolean
    fun stop()
}

internal class AndroidSilentAudioTrack : SilentAudioBackend {
    private var track: AudioTrack? = null

    override val isPlaying: Boolean
        get() = track != null

    override fun start(): Boolean {
        if (track != null) return true
        var candidate: AudioTrack? = null
        return try {
            val rate = 8_000
            val built = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(rate * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            candidate = built
            val silence = ShortArray(rate)
            check(built.write(silence, 0, silence.size) == silence.size) { "AudioTrack write short" }
            check(built.setLoopPoints(0, silence.size, -1) == AudioTrack.SUCCESS) { "AudioTrack loop failed" }
            built.play()
            check(built.playState == AudioTrack.PLAYSTATE_PLAYING) { "AudioTrack not playing" }
            track = built
            true
        } catch (_: Throwable) {
            runCatching { candidate?.release() }
            false
        }
    }

    override fun stop() {
        runCatching {
            track?.pause()
            track?.flush()
            track?.release()
        }
        track = null
    }
}

/**
 * 活体任务期后台静音音频保活调度器（线程安全，供 [RuntimeLifecycleSupervisor] 与设置页共用）。
 */
object BackgroundAudioKeepAlive {
    private const val PREFS_NAME = "taixu_background_protection"
    private const val KEY_SILENT_AUDIO = "silent_audio_enabled"

    data class Status(
        val enabled: Boolean = false,
        val active: Boolean = false,
        val hasActiveLease: Boolean = false,
        val appInForeground: Boolean = true,
        val failed: Boolean = false,
    )

    private val lock = Any()
    private var backend: SilentAudioBackend = AndroidSilentAudioTrack()
    private var enabled: Boolean = false
    private var hasActiveLease: Boolean = false
    private var appInForeground: Boolean = true
    private var failed: Boolean = false

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    fun initialize(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            enabled = prefs.getBoolean(KEY_SILENT_AUDIO, false)
            failed = false
            reconcileLocked()
        }
    }

    fun isEnabled(): Boolean = synchronized(lock) { enabled }

    fun setEnabled(context: Context, value: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SILENT_AUDIO, value)
            .apply()
        synchronized(lock) {
            enabled = value
            if (!value) failed = false
            reconcileLocked()
        }
    }

    fun onLeaseStateChanged(active: Boolean) {
        synchronized(lock) {
            hasActiveLease = active
            if (!active) failed = false
            reconcileLocked()
        }
    }

    fun onForegroundChanged(inForeground: Boolean) {
        synchronized(lock) {
            appInForeground = inForeground
            if (inForeground) failed = false
            reconcileLocked()
        }
    }

    fun statusSummary(): String {
        val snap = _status.value
        return when {
            !snap.enabled -> "未启用（仅在智能体/工作流后台运行且切换离屏时，按需播放零音量保活音轨）"
            snap.active -> "保活激活中 · 后台运行静音保护已开启"
            snap.failed -> "静音音频初始化失败，当前已退回常规 WakeLock 保活"
            snap.hasActiveLease && snap.appInForeground -> "已就绪 · 应用当前在前台（退至后台后自动介入）"
            else -> "已就绪 · 待命（无活跃后台任务，未占用音频通道）"
        }
    }

    internal fun installBackendForTest(testBackend: SilentAudioBackend) {
        synchronized(lock) {
            backend.stop()
            backend = testBackend
            enabled = false
            hasActiveLease = false
            appInForeground = true
            failed = false
            publishLocked()
        }
    }

    internal fun resetDefaultBackendForTest() {
        synchronized(lock) {
            backend.stop()
            backend = AndroidSilentAudioTrack()
            enabled = false
            hasActiveLease = false
            appInForeground = true
            failed = false
            publishLocked()
        }
    }

    private fun reconcileLocked() {
        val want = BackgroundAudioPolicy.shouldPlay(
            enabled = enabled,
            hasActiveLease = hasActiveLease,
            appInForeground = appInForeground,
        )
        if (want) {
            if (!backend.isPlaying) {
                failed = !backend.start()
            }
        } else {
            if (backend.isPlaying) {
                backend.stop()
            }
            failed = false
        }
        publishLocked()
    }

    private fun publishLocked() {
        _status.value = Status(
            enabled = enabled,
            active = backend.isPlaying,
            hasActiveLease = hasActiveLease,
            appInForeground = appInForeground,
            failed = failed,
        )
    }
}
