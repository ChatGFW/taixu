package top.wkbin.taixu.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskWaitMode
import top.wkbin.taixu.runtime.virtualdisplay.TwinPhonePresence
import top.wkbin.taixu.runtime.virtualdisplay.TwinPhoneStickyKind
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.theme.semanticColors

/**
 * 挂载 [TwinPhoneLayer]：小窗状态 chip + 流光；大窗圆角下挂软导航与接管条。
 * SurfaceView 常挂；无任务时 [miniVisible]=false。
 */
@Composable
internal fun ChatTwinHost(
    bottomInsets: WindowInsets,
    phonePage: Boolean,
    phoneFullscreen: Boolean,
    phoneTaskActive: Boolean,
    twinAspect: Float,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    twin: @Composable () -> Unit,
    /** 顶栏左侧搜索入口的开关由父层（ChatAdaptiveLayout）持有，避免顶栏与底栏两处状态。 */
    appSearchOpen: Boolean = false,
    onAppSearchDismiss: () -> Unit = {},
) {
    val twinCoordinator = koinInject<VirtualDisplayCoordinator>()
    val scope = rememberCoroutineScope()
    val twinWaiting by twinCoordinator.phoneTasks.waiting.collectAsStateWithLifecycle()
    val twinRunning by twinCoordinator.phoneTasks.runningSession.collectAsStateWithLifecycle()
    val twinSticky by TwinPhonePresence.stickyResult.collectAsStateWithLifecycle()
    val miniPinned by TwinPhonePresence.miniPinned.collectAsStateWithLifecycle()
    val takeOverNudge by TwinPhonePresence.takeOverNudge.collectAsStateWithLifecycle()
    val showMini = phoneTaskActive || miniPinned
    TwinPhonePresence.previewVisible = phonePage || showMini
    val context = LocalContext.current
    val takeoverNudgeText = stringResource(R.string.chat_twin_takeover_nudge)
    LaunchedEffect(takeOverNudge) {
        if (takeOverNudge <= 0L) return@LaunchedEffect
        Toast.makeText(context, takeoverNudgeText, Toast.LENGTH_SHORT).show()
    }
    val sem = semanticColors()
    val stickyBadge = when (twinSticky?.kind) {
        TwinPhoneStickyKind.Done -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_done), sem.success,
        )
        TwinPhoneStickyKind.Failed -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_failed), RuntimeTheme.colorScheme.error,
        )
        TwinPhoneStickyKind.Cancelled -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_cancelled), RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        null -> null
    }
    val waitBadge = when (twinWaiting?.mode) {
        PhoneTaskWaitMode.HANDOFF -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_need), sem.warning, breath = true,
        )
        PhoneTaskWaitMode.CONFIRM -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_confirm), sem.warning, breath = true,
        )
        PhoneTaskWaitMode.PAUSE -> TwinMiniBadge(
            stringResource(R.string.chat_twin_mini_paused), sem.warning,
        )
        null -> null
    }
    val glowKind = when {
        twinSticky?.kind == TwinPhoneStickyKind.Done -> TwinGlowKind.Done
        twinSticky?.kind == TwinPhoneStickyKind.Failed ||
            twinSticky?.kind == TwinPhoneStickyKind.Cancelled -> TwinGlowKind.Failed
        twinWaiting != null -> TwinGlowKind.Need
        else -> TwinGlowKind.Running
    }
    TwinPhoneLayer(
        bottomInsets = bottomInsets,
        expanded = phonePage,
        immersive = phoneFullscreen,
        miniVisible = showMini,
        sweepActive = showMini,
        contentAspect = twinAspect,
        glowKind = glowKind,
        badge = stickyBadge ?: waitBadge,
        onExpand = onExpand,
        onCollapse = onCollapse,
        expandedChrome = if (phonePage && !phoneFullscreen) {
            {
                TwinPhoneChromeBar(
                    onInjectKey = { keyCode ->
                        // 仅自动操控中锁软键；接手/暂停等待时与画面触控一并放开。
                        val session = twinWaiting?.sessionId
                            ?: twinRunning
                            ?: VirtualDisplayCoordinator.DEFAULT_SESSION_ID
                        if (twinRunning != null && twinWaiting == null) {
                            TwinPhonePresence.nudgeTakeOver()
                        } else {
                            scope.launch {
                                twinCoordinator.injectKey(sessionId = session, keyCode = keyCode)
                            }
                        }
                    },
                ) {
                    TwinPhoneExpandedChrome(
                        waiting = twinWaiting,
                        runningSession = twinRunning,
                        onTakeOver = { twinCoordinator.takeOverPhoneTask(it) },
                        onResume = { twinCoordinator.resumePhoneTask(it) },
                        onCancel = { twinCoordinator.cancelPhoneTask(it) },
                        onMoveToMain = { session ->
                            scope.launch {
                                twinCoordinator.bringCurrentAppToMainDisplay(session)
                                    .onFailure { err ->
                                        Toast.makeText(context, err.message ?: "屏上没有能挪到主屏的应用", Toast.LENGTH_SHORT).show()
                                    }
                            }
                        },
                        onRestartDisplay = { session ->
                            scope.launch {
                                twinCoordinator.closeSession(session)
                                val displayId = twinCoordinator.ensureVirtualDisplay(session)
                                val msg = if (displayId != null) "后台屏已重启" else twinCoordinator.creationFailure(session)
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onCloseDisplay = { session ->
                            scope.launch {
                                twinCoordinator.closeSession(session)
                                TwinPhonePresence.unpinMini()
                                onCollapse()
                                Toast.makeText(context, "后台屏已关闭", Toast.LENGTH_SHORT).show()
                            }
                        },
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            null
        },
    ) {
        CompositionLocalProvider(
            LocalTwinPreviewVisible provides (phonePage || showMini),
            LocalTwinPhoneExpanded provides phonePage,
        ) {
            twin()
        }
    }
    if (appSearchOpen) {
        TwinAppSearchDialog(
            onDismiss = onAppSearchDismiss,
            onPick = { packageName ->
                onAppSearchDismiss()
                val session = twinWaiting?.sessionId
                    ?: twinRunning
                    ?: VirtualDisplayCoordinator.DEFAULT_SESSION_ID
                scope.launch {
                    twinCoordinator.launchApp(sessionId = session, packageName = packageName)
                }
            },
        )
    }
}
