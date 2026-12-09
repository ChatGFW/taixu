package top.wkbin.taixu.ui.chat

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.core.datastore.LightweightAiPreferences
import top.wkbin.taixu.harness.audio.OpenAiAudioTranscriptionClient
import top.wkbin.taixu.harness.audio.SttEndpointConfig
import top.wkbin.taixu.harness.audio.TranscriptionOutcome
import top.wkbin.taixu.runtime.audio.PushToTalkRecorder
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf

/**
 * 输入框小玄猫的"按住说话"双通道引擎：
 * - 若已配置 OpenAI `/v1/audio/transcriptions` 接口，使用自研 PCM 录音器 + 云端转写（国行免 Google）；
 * - 否则回退尝试系统 `SpeechRecognizer` / Android 12+ 端侧识别；
 * - 若系统无可用引擎，置 [needsSetup] 引导点击弹出配置/系统引导窗。
 */
@Stable
internal class ComposerVoiceInput(
    private val startImpl: () -> Unit,
    private val stopImpl: () -> Unit,
    private val cancelImpl: () -> Unit = {},
) {
    var listening by mutableStateOf(false)
        internal set
    var transcribing by mutableStateOf(false)
        internal set
    var partial by mutableStateOf("")
        internal set
    var hint by mutableStateOf<String?>(null)
        internal set
    var needsSetup by mutableStateOf(false)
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
    val scope = rememberCoroutineScope()
    val latestOnResult by rememberUpdatedState(onResult)

    val aiPrefs = previewOrNull { koinInject<LightweightAiPreferences>() }
    val sttClient = previewOrNull { koinInject<OpenAiAudioTranscriptionClient>() }
    val aiConfig by aiPrefs?.config?.collectAsStateWithLifecycle(LightweightAiConfig())
        ?: previewStateOf(LightweightAiConfig())
    val latestConfig by rememberUpdatedState(aiConfig)

    val recorder = remember(context) { PushToTalkRecorder(context) }
    val recognizerHolder = remember { arrayOfNulls<SpeechRecognizer>(1) }
    var activeModeRemote by remember { mutableStateOf(false) }
    lateinit var handle: ComposerVoiceInput

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        handle.needsSetup = false
        handle.hint = if (granted) "已授权，再按住我说话" else "需要麦克风权限才能语音输入"
    }

    handle = remember {
        ComposerVoiceInput(
            startImpl = {
                handle.hint = null
                handle.needsSetup = false
                handle.partial = ""
                if (!hasMic(context)) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    return@ComposerVoiceInput
                }

                val cfg = latestConfig
                if (cfg.hasRemoteStt && sttClient != null) {
                    activeModeRemote = true
                    if (recorder.start()) {
                        handle.listening = true
                    } else {
                        handle.hint = "无法启动麦克风录音"
                    }
                    return@ComposerVoiceInput
                }

                activeModeRemote = false
                val recognizer = createBestSystemRecognizer(context, recognizerHolder)
                if (recognizer == null) {
                    handle.needsSetup = true
                    handle.hint = "系统无语音引擎，点我配置"
                    return@ComposerVoiceInput
                }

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
                        when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                handle.hint = "没听清，再说一次？"
                            }
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                handle.hint = "需要麦克风权限才能语音输入"
                            }
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                                handle.needsSetup = true
                                handle.hint = "系统语音需联网，点我改用云端转写"
                            }
                            else -> {
                                handle.needsSetup = true
                                handle.hint = "系统无语音引擎，点我配置"
                            }
                        }
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                runCatching { recognizer.startListening(intent) }
                    .onSuccess { handle.listening = true }
                    .onFailure {
                        handle.needsSetup = true
                        handle.hint = "系统无语音引擎，点我配置"
                    }
            },
            stopImpl = {
                if (!handle.listening) return@ComposerVoiceInput
                if (activeModeRemote && sttClient != null) {
                    handle.listening = false
                    handle.transcribing = true
                    val cfg = latestConfig
                    scope.launch {
                        try {
                            val wav = recorder.stopToWav()
                            if (wav == null) {
                                handle.hint = "说话时间太短"
                                return@launch
                            }
                            when (
                                val out = sttClient.transcribe(
                                    wav,
                                    SttEndpointConfig(cfg.sttBaseUrl, cfg.sttModel, cfg.sttApiKey),
                                )
                            ) {
                                is TranscriptionOutcome.Success -> latestOnResult(out.text)
                                is TranscriptionOutcome.Failure -> {
                                    handle.needsSetup = out.message.contains("认证") || out.message.contains("地址") || out.message.contains("404")
                                    handle.hint = out.message
                                }
                            }
                        } finally {
                            handle.transcribing = false
                        }
                    }
                } else {
                    runCatching { recognizerHolder[0]?.stopListening() }
                }
            },
            cancelImpl = {
                val wasListening = handle.listening
                handle.listening = false
                handle.partial = ""
                if (wasListening) {
                    handle.hint = "已取消语音"
                    if (activeModeRemote) recorder.cancel() else runCatching { recognizerHolder[0]?.cancel() }
                }
            },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder.release()
            runCatching { recognizerHolder[0]?.destroy() }
            recognizerHolder[0] = null
        }
    }
    return handle
}

private fun createBestSystemRecognizer(
    context: Context,
    holder: Array<SpeechRecognizer?>,
): SpeechRecognizer? {
    holder[0]?.let { return it }
    val instance = when {
        SpeechRecognizer.isRecognitionAvailable(context) -> SpeechRecognizer.createSpeechRecognizer(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ->
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else -> null
    }
    holder[0] = instance
    return instance
}

private fun hasMic(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Bundle?.firstText(): String? =
    this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
