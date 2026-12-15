package top.wkbin.taixu.ui.chat

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Calendar
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.XuanCatConfig
import top.wkbin.taixu.core.datastore.XuanCatPreferences
import top.wkbin.taixu.core.model.XuanCatMood
import top.wkbin.taixu.runtime.audio.VoiceCaptureController
import top.wkbin.taixu.runtime.audio.VoiceVadSnapshot
import top.wkbin.taixu.ui.components.LocalSlimModeConfig
import top.wkbin.taixu.ui.components.TaiXuXuanCat
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

/**
 * 趴在输入框上沿的小玄猫：
 * - 执行任务 → 执行态 + 实时状态气泡；正在输入 → 竖耳聆听；语音 VAD 捕获人声 → 聆听声波；
 * - 闲置 90 秒或夜间 0–5 点 → 打盹；点一下 → 开心并说一句话。
 * 通过 zIndex 叠在输入框上方并下沉 14dp，形成"趴着"的视觉，不占额外布局高度太多。
 */
@Composable
internal fun ComposerXuanCatPerch(
    running: Boolean,
    status: String?,
    typing: Boolean,
    awaitingApproval: Boolean = false,
    onRevealApproval: () -> Unit = {},
    onVoiceText: (String) -> Unit = {},
) {
    val prefs = previewOrNull { koinInject<XuanCatPreferences>() }
    val config by prefs?.config?.collectAsStateWithLifecycle(XuanCatConfig())
        ?: previewStateOf(XuanCatConfig())
    if (!config.perchOnComposer || LocalSlimModeConfig.current.hideXuanCat) return

    val voice = previewOrNull { koinInject<VoiceCaptureController>() }
    val vad by voice?.snapshot?.collectAsStateWithLifecycle() ?: previewStateOf(VoiceVadSnapshot())
    val speech = rememberComposerVoiceInput(onVoiceText)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val cancelThresholdPx = with(LocalDensity.current) { 48.dp.toPx() }
    var cancellingVoice by remember { mutableStateOf(false) }
    var showVoiceSetupDialog by remember { mutableStateOf(false) }
    LaunchedEffect(speech.hint, speech.needsSetup) {
        if (speech.hint != null) {
            delay(if (speech.needsSetup) 6_500L else 2_500L)
            speech.hint = null
            speech.needsSetup = false
        }
    }

    var lastActivityAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var drowsy by remember { mutableStateOf(false) }
    var petEpoch by remember { mutableIntStateOf(0) }
    var petting by remember { mutableStateOf(false) }
    var justFinished by remember { mutableStateOf(false) }
    var wasRunning by remember { mutableStateOf(running) }

    LaunchedEffect(running, typing, vad.speaking, petEpoch, awaitingApproval, speech.listening, speech.transcribing) {
        lastActivityAt = System.currentTimeMillis()
        drowsy = false
    }
    LaunchedEffect(lastActivityAt) {
        delay(IDLE_SLEEP_MS)
        drowsy = true
    }
    LaunchedEffect(petEpoch) {
        if (petEpoch > 0) {
            petting = true
            delay(2_400L)
            petting = false
        }
    }
    LaunchedEffect(running) {
        if (wasRunning && !running) {
            justFinished = true
            delay(3_000L)
            justFinished = false
        }
        wasRunning = running
    }

    val hour = remember(drowsy) { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val mood = when {
        speech.listening -> XuanCatMood.LISTENING
        speech.transcribing -> XuanCatMood.THINKING
        awaitingApproval -> XuanCatMood.ALERT
        petting -> XuanCatMood.HAPPY
        vad.speaking -> XuanCatMood.LISTENING
        running && status.isThinkingStatus() -> XuanCatMood.THINKING
        running -> XuanCatMood.WORKING
        justFinished -> XuanCatMood.HAPPY
        typing -> XuanCatMood.LISTENING
        drowsy || hour in 0..5 -> XuanCatMood.SLEEPING
        else -> XuanCatMood.IDLE
    }
    val bubble: String? = when {
        speech.listening && cancellingVoice -> "松手取消语音"
        speech.listening -> speech.partial.ifBlank { "在听，松手结束（上滑取消）" }
        speech.transcribing -> "识别中…"
        speech.hint != null -> speech.hint
        awaitingApproval -> "等你批准喵，点我去看"
        petting -> PERCH_WHISPERS[(petEpoch - 1).coerceAtLeast(0) % PERCH_WHISPERS.size]
        vad.speaking -> "我在听…"
        running -> status?.trim()?.takeIf { it.isNotEmpty() } ?: "执行中，稍等喵…"
        justFinished -> "搞定啦～"
        typing -> null
        mood == XuanCatMood.SLEEPING -> "Zzz…"
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(1f)
            .offset(y = 14.dp)
            .padding(end = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        verticalAlignment = Alignment.Top,
    ) {
        AnimatedVisibility(visible = bubble != null, enter = fadeIn(), exit = fadeOut()) {
            val isCancelling = speech.listening && cancellingVoice
            Surface(
                shape = RoundedCornerShape(12.dp, 12.dp, 2.dp, 12.dp),
                color = if (isCancelling) {
                    RuntimeTheme.colorScheme.errorContainer
                } else {
                    RuntimeTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f)
                },
                modifier = Modifier
                    .widthIn(max = 220.dp)
                    .then(if (speech.needsSetup) Modifier.clickable { showVoiceSetupDialog = true } else Modifier),
            ) {
                Text(
                    text = bubble.orEmpty(),
                    style = RuntimeTheme.typography.labelSmall,
                    color = if (isCancelling) {
                        RuntimeTheme.colorScheme.onErrorContainer
                    } else {
                        RuntimeTheme.colorScheme.onSecondaryContainer
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
        Box(
            modifier = Modifier.pointerInput(awaitingApproval) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val deadline = SystemClock.uptimeMillis() + viewConfiguration.longPressTimeoutMillis
                    var activated = false
                    var releasedEarly = false
                    var movedTooFar = false
                    try {
                        while (!releasedEarly && !movedTooFar) {
                            val remaining = deadline - SystemClock.uptimeMillis()
                            if (remaining <= 0L) {
                                activated = true
                                break
                            }
                            val event = withTimeoutOrNull(remaining) { awaitPointerEvent() }
                            if (event == null) {
                                activated = true
                                break
                            }
                            val pointer = event.changes.firstOrNull { it.id == down.id }
                            if (pointer == null || !pointer.pressed) {
                                releasedEarly = true
                            } else if ((pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                movedTooFar = true
                            }
                        }

                        if (!activated) {
                            if (releasedEarly && !movedTooFar) {
                                when {
                                    speech.needsSetup -> showVoiceSetupDialog = true
                                    awaitingApproval -> onRevealApproval()
                                    else -> petEpoch++
                                }
                            }
                            return@awaitEachGesture
                        }

                        cancellingVoice = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        speech.start()
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            cancellingVoice = (down.position.y - pointer.position.y) >= cancelThresholdPx
                            pointer.consume()
                            if (!pointer.pressed) break
                        }
                        if (cancellingVoice) speech.cancel() else speech.stop()
                    } finally {
                        cancellingVoice = false
                    }
                }
            },
        ) {
            TaiXuXuanCat(mood = mood, size = 40.dp)
        }
    }

    if (showVoiceSetupDialog) {
        val aiPrefs = previewOrNull { koinInject<top.wkbin.taixu.core.datastore.LightweightAiPreferences>() }
        val aiConfig by aiPrefs?.config?.collectAsStateWithLifecycle(top.wkbin.taixu.core.datastore.LightweightAiConfig())
            ?: previewStateOf(top.wkbin.taixu.core.datastore.LightweightAiConfig())
        VoiceRecognitionSetupDialog(
            initial = aiConfig,
            onDismiss = { showVoiceSetupDialog = false },
            onClear = {
                scope.launch { aiPrefs?.clearSttConfig() }
                speech.needsSetup = false
                speech.hint = null
                showVoiceSetupDialog = false
            },
            onSave = { baseUrl, model, apiKey ->
                scope.launch { aiPrefs?.setSttConfig(baseUrl, model, apiKey) }
                speech.needsSetup = false
                speech.hint = "已保存，再长按我说话"
                showVoiceSetupDialog = false
            },
        )
    }
}

private fun String?.isThinkingStatus(): Boolean {
    val s = this?.lowercase() ?: return false
    return "思考" in s || "推理" in s || "thinking" in s || "reason" in s
}

private const val IDLE_SLEEP_MS = 90_000L

private val PERCH_WHISPERS = listOf(
    "长按我可以语音输入喵",
    "喵～有什么要我做的？",
    "别戳啦，我在帮你看着呢",
    "满血复活！",
    "写代码记得喝水喵",
)
