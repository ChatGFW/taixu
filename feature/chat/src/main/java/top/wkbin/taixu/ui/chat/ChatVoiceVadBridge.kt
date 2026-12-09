package top.wkbin.taixu.ui.chat

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.core.datastore.LightweightAiPreferences
import top.wkbin.taixu.runtime.audio.VoiceCaptureController
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf

/**
 * 说话自动打断 TTS（Barge-in）桥接：
 * - 仅在用户开启轻量语音 VAD、开启朗读打断、授予 RECORD_AUDIO 权限且 TTS 正在播报时按需启动；
 * - 一旦检测到有效人声（SpeechStart），立即在主线程打断当前朗读并自动停采，零平时耗电。
 */
@Composable
internal fun ChatVoiceBargeInEffect(
    ttsSpeaking: Boolean,
    onBargeIn: () -> Unit,
) {
    val preferences = previewOrNull { koinInject<LightweightAiPreferences>() }
    val controller = previewOrNull { koinInject<VoiceCaptureController>() }
    val config by preferences?.config?.collectAsStateWithLifecycle(LightweightAiConfig())
        ?: previewStateOf(LightweightAiConfig())
    val latestOnBargeIn by rememberUpdatedState(onBargeIn)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val shouldListen = config.vadEnabled &&
        config.vadBargeInTts &&
        ttsSpeaking &&
        controller?.hasRecordPermission() == true

    DisposableEffect(shouldListen, config.vadSensitivity, controller) {
        if (!shouldListen) {
            onDispose {}
        } else {
            val activeController = controller
            activeController.start(
                sensitivity = config.vadSensitivity,
                onSpeechStart = { mainHandler.post { latestOnBargeIn() } },
            )
            onDispose { activeController.stop() }
        }
    }
}
