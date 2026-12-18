package top.wkbin.taixu.ui.chat

import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.HarnessMessage
import java.util.Locale

internal data class ChatSpeechToggle(
    val enabled: Boolean,
    val onToggle: () -> Unit,
    val messageSpeech: MessageSpeechController? = null,
    val onStop: () -> Unit = {},
)

internal val LocalMessageSpeech = staticCompositionLocalOf<MessageSpeechController?> { null }

/** 单条助手消息的语音播报控制器，复用 ChatSpeech 的同一个 TTS 引擎。 */
internal class MessageSpeechController(
    private val engine: SystemChatSpeech,
    private val ensureStarted: () -> Unit,
) {
    private data class Pending(val messageId: String, val text: String, val token: Int)

    var speakingMessageId by mutableStateOf<String?>(null)
        private set
    private var pending: Pending? = null
    private var activeToken = 0

    fun toggle(messageId: String, text: String) {
        if (speakingMessageId == messageId) {
            stop()
            return
        }
        val body = text.trim()
        if (body.isEmpty()) return
        engine.stop()
        activeToken++
        val token = activeToken
        pending = null
        speakingMessageId = messageId
        ensureStarted()
        val started = engine.isReady && engine.speakManual(body, token)
        if (!started && activeToken == token && speakingMessageId == messageId) {
            pending = Pending(messageId, body, token)
        }
    }

    fun onEngineReady() {
        val request = pending ?: return
        pending = null
        if (activeToken != request.token || speakingMessageId != request.messageId) return
        if (!engine.speakManual(request.text, request.token)) clear()
    }

    fun onUtteranceEvent(utteranceId: String?, active: Boolean, done: Boolean) {
        if (active) return
        if (utteranceId == null) {
            if (!done) clear()
            return
        }
        if (speakingMessageId == null) return
        if (!utteranceId.startsWith("manual-$activeToken-")) return
        // 分片朗读仅在最后一个分片完成时结束；中断/错误则立即清理。
        if (!done || utteranceId.endsWith("-last")) clear()
    }

    fun clear() {
        activeToken++
        pending = null
        speakingMessageId = null
    }

    fun stop() {
        pending = null
        speakingMessageId = null
        activeToken++
        engine.stop()
    }
}

/** Speech belongs to the visible chat; leaving it releases the engine and queued audio. */
@Composable
internal fun rememberChatSpeech(
    sessionId: String,
    messages: List<HarnessMessage>,
    running: Boolean,
    initializing: Boolean,
): ChatSpeechToggle? {
    if (LocalInspectionMode.current) return null
    val preferences = koinInject<AgentPreferences>()
    val enabled by preferences.autoReadReplies.collectAsStateWithLifecycle(false)
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    val gate = remember { ChatSpeechGate() }
    val messageRef = remember { arrayOfNulls<MessageSpeechController>(1) }
    val fail = rememberUpdatedState {
        ready = false
        messageRef[0]?.clear()
        Toast.makeText(context, R.string.chat_speech_unavailable, Toast.LENGTH_LONG).show()
        scope.launch { preferences.setAutoReadReplies(false) }
    }
    val engine = remember(context) {
        SystemChatSpeech(
            context = context,
            onSpeakingChanged = { speaking = it },
            onUtteranceEvent = { id, active, done -> messageRef[0]?.onUtteranceEvent(id, active, done) },
            onFailure = { fail.value() },
        )
    }
    val startEngine = {
        if (!engine.isReady) engine.start { ready = true }
    }
    val messageSpeech = remember(engine) { MessageSpeechController(engine, startEngine) }.also { messageRef[0] = it }
    val lifecycleOwner = LocalLifecycleOwner.current
    var active by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> active = true
                Lifecycle.Event.ON_PAUSE -> active = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    ChatVoiceBargeInEffect(
        ttsSpeaking = active && (enabled || messageSpeech.speakingMessageId != null) && speaking,
        onBargeIn = { messageSpeech.stop() },
    )
    DisposableEffect(engine) { onDispose { engine.close() } }
    LaunchedEffect(ready) { if (ready) messageSpeech.onEngineReady() }
    LaunchedEffect(enabled, ready) { if (enabled && !engine.isReady) startEngine() }
    LaunchedEffect(enabled) {
        if (!enabled && messageSpeech.speakingMessageId == null) engine.stop()
    }
    LaunchedEffect(sessionId) {
        engine.stop()
        messageSpeech.clear()
        gate.update(sessionId, emptyList(), false, false)
    }
    LaunchedEffect(sessionId, enabled, initializing, running, messages, ready) {
        gate.update(sessionId, messages, running, enabled && !initializing)
        if (ready && enabled) gate.drain().forEach(engine::speak)
    }
    return ChatSpeechToggle(
        enabled = enabled,
        onToggle = {
            if (enabled) engine.stop()
            scope.launch { preferences.setAutoReadReplies(!enabled) }
        },
        messageSpeech = messageSpeech,
        onStop = {
            if (messageSpeech.speakingMessageId != null) messageSpeech.stop()
            engine.stop()
        },
    )
}

internal class SystemChatSpeech(
    private val context: android.content.Context,
    private val onSpeakingChanged: (Boolean) -> Unit,
    private val onUtteranceEvent: (String?, Boolean, Boolean) -> Unit = { _, _, _ -> },
    private val onFailure: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var generation = 0
    private var failed = false
    private var ready = false

    val isReady: Boolean get() = ready && tts != null

    fun start(onReady: () -> Unit) {
        close()
        val current = ++generation
        failed = false
        try {
            tts = TextToSpeech(context) { status ->
                handler.post {
                    if (current != generation) return@post
                    val engine = tts ?: return@post
                    if (status != TextToSpeech.SUCCESS) {
                        fail()
                    } else {
                        val language = engine.setLanguage(Locale.getDefault())
                        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                            fail()
                        } else {
                            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {
                                    handler.post {
                                        if (current == generation) {
                                            onSpeakingChanged(true)
                                            onUtteranceEvent(utteranceId, true, false)
                                        }
                                    }
                                }

                                override fun onDone(utteranceId: String?) {
                                    handler.post {
                                        if (current == generation) {
                                            onSpeakingChanged(false)
                                            onUtteranceEvent(utteranceId, false, true)
                                        }
                                    }
                                }

                                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                    handler.post {
                                        if (current == generation) {
                                            onSpeakingChanged(false)
                                            onUtteranceEvent(utteranceId, false, false)
                                        }
                                    }
                                }

                                @Deprecated("Required by platform")
                                override fun onError(utteranceId: String?) {
                                    handler.post {
                                        if (current == generation) {
                                            onSpeakingChanged(false)
                                            onUtteranceEvent(utteranceId, false, false)
                                            fail()
                                        }
                                    }
                                }
                            })
                            ready = true
                            onReady()
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            fail()
        }
    }

    fun speak(text: String) {
        val engine = tts ?: return
        if (!ready) return
        val utteranceBase = System.nanoTime()
        text.chunked(TextToSpeech.getMaxSpeechInputLength()).forEachIndexed { index, chunk ->
            if (engine.speak(chunk, TextToSpeech.QUEUE_ADD, null, "chat-$utteranceBase-$index") == TextToSpeech.ERROR) {
                fail()
                return
            }
        }
    }

    fun speakManual(text: String, token: Int): Boolean {
        val engine = tts ?: return false
        if (!ready) return false
        val chunks = text.chunked(TextToSpeech.getMaxSpeechInputLength())
        if (chunks.isEmpty()) return false
        chunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val suffix = if (index == chunks.lastIndex) "-last" else ""
            if (engine.speak(chunk, mode, null, "manual-$token-$index$suffix") == TextToSpeech.ERROR) {
                fail()
                return false
            }
        }
        return true
    }

    fun stop() {
        onSpeakingChanged(false)
        tts?.stop()
    }

    fun close() {
        generation++
        ready = false
        onSpeakingChanged(false)
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private fun fail() {
        if (failed) return
        failed = true
        close()
        onFailure()
    }
}
