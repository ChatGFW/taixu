package top.wkbin.taixu.ui.chat

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * 输入框小玄猫的"按住说话"：复用系统自带语音识别服务，不打包任何模型。
 * 按下 [start]、松手 [stop]，识别结果通过 onResult 回填输入框；无识别服务或未授权时给出提示文本。
 */
@Stable
internal class ComposerVoiceInput(
    private val startImpl: () -> Unit,
    private val stopImpl: () -> Unit,
    private val cancelImpl: () -> Unit = {},
) {
    var listening by mutableStateOf(false)
        internal set
    var partial by mutableStateOf("")
        internal set
    var hint by mutableStateOf<String?>(null)
        internal set

    fun start() = startImpl()
    fun stop() = stopImpl()
    fun cancel() = cancelImpl()
}

@Composable
internal fun rememberComposerVoiceInput(onResult: (String) -> Unit): ComposerVoiceInput {
    if (LocalInspectionMode.current || LocalActivityResultRegistryOwner.current == null) {
        return remember { ComposerVoiceInput({}, {}, {}) }
    }
    val context = LocalContext.current
    val latestOnResult by rememberUpdatedState(onResult)
    val recognizerHolder = remember { arrayOfNulls<SpeechRecognizer>(1) }
    lateinit var handle: ComposerVoiceInput

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        handle.hint = if (granted) "已授权，再按住我说话" else "需要麦克风权限才能语音输入"
    }

    handle = remember {
        ComposerVoiceInput(
            startImpl = {
                if (!hasMic(context)) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    handle.hint = "此设备没有可用的语音识别服务"
                } else {
                    val recognizer = recognizerHolder[0]
                        ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizerHolder[0] = it }
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) = Unit
                        override fun onBeginningOfSpeech() = Unit
                        override fun onRmsChanged(rmsdB: Float) = Unit
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() = Unit
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        override fun onPartialResults(partialResults: Bundle?) {
                            handle.partial = partialResults.firstText().orEmpty()
                        }
                        override fun onResults(results: Bundle?) {
                            val text = results.firstText()?.trim().orEmpty()
                            handle.listening = false
                            handle.partial = ""
                            if (text.isNotEmpty()) latestOnResult(text) else handle.hint = "没听清，再说一次？"
                        }
                        override fun onError(error: Int) {
                            handle.listening = false
                            handle.partial = ""
                            handle.hint = when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没听清，再说一次？"
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "需要麦克风权限才能语音输入"
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别需要联网"
                                else -> "语音识别暂不可用"
                            }
                        }
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    }
                    handle.hint = null
                    handle.partial = ""
                    runCatching { recognizer.startListening(intent) }
                        .onSuccess { handle.listening = true }
                        .onFailure { handle.hint = "语音识别暂不可用" }
                }
            },
            stopImpl = {
                if (handle.listening) runCatching { recognizerHolder[0]?.stopListening() }
            },
            cancelImpl = {
                val wasListening = handle.listening
                handle.listening = false
                handle.partial = ""
                if (wasListening) {
                    handle.hint = "已取消语音"
                    runCatching { recognizerHolder[0]?.cancel() }
                }
            },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recognizerHolder[0]?.destroy() }
            recognizerHolder[0] = null
        }
    }
    return handle
}

private fun hasMic(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Bundle?.firstText(): String? =
    this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
