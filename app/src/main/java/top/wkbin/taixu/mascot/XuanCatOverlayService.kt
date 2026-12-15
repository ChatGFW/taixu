package top.wkbin.taixu.mascot

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import top.wkbin.taixu.MainActivity
import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.datastore.XuanCatConfig
import top.wkbin.taixu.core.datastore.XuanCatPreferences
import top.wkbin.taixu.core.model.XuanCatDisplayMode
import top.wkbin.taixu.core.model.XuanCatMood
import top.wkbin.taixu.core.model.XuanCatState
import top.wkbin.taixu.core.model.resolveXuanCatState
import top.wkbin.taixu.harness.session.InteractiveSessionControl
import top.wkbin.taixu.runtime.audio.VoiceCaptureController
import top.wkbin.taixu.runtime.gui.WorkflowGuiHudBridge
import top.wkbin.taixu.ui.chat.floating.FloatingChatService
import top.wkbin.taixu.ui.components.TaiXuXuanCatIslandPill
import top.wkbin.taixu.ui.components.TaiXuXuanCatPetBadge
import top.wkbin.taixu.ui.theme.TaiXuTheme

/**
 * 太墟·小玄猫全局悬浮窗服务（灵动岛胶囊 + 侧边可拖拽桌宠 + 二合一模式）：
 * - 全程使用纯矢量 Compose Canvas，零位图/模型内存负担；
 * - 响应 [WorkflowGuiHudBridge.Session.overlayVisible]，在手机操控截屏期间自动遁形，不遮挡界面识别。
 */
class XuanCatOverlayService : Service() {

    private val xuanCatPrefs: XuanCatPreferences by inject()
    private val hud: WorkflowGuiHudBridge by inject()
    private val harnessLoop: InteractiveSessionControl by inject()
    private val voiceController: VoiceCaptureController by inject()
    private val approvalRepository: AgentApprovalRepository by inject()

    private var overlayWindow: XuanCatOverlayWindow? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var currentConfig by mutableStateOf(XuanCatConfig())
    private var currentState by mutableStateOf(
        XuanCatState(mood = XuanCatMood.IDLE, statusText = "待命中"),
    )
    private var islandExpanded by mutableStateOf(false)
    private var petDockedOnLeft by mutableStateOf(false)
    private var petPeekHidden by mutableStateOf(false)
    private var petPeekOutFraction by mutableFloatStateOf(0f)
    private var petQuickMenu by mutableStateOf(false)

    private var autoHideJob: Job? = null
    private var petJob: Job? = null
    private var previousPendingApprovals = 0
    private var previousState: XuanCatState? = null
    private lateinit var edgePeek: XuanCatEdgePeek

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: run {
            stopSelf()
            return
        }
        edgePeek = XuanCatEdgePeek(
            main = Handler(Looper.getMainLooper()),
            canPeek = {
                !effectiveIslandMode(currentConfig, currentState) &&
                    currentConfig.edgePeekEnabled &&
                    petPeekHidden &&
                    !petQuickMenu &&
                    !currentState.active &&
                    currentState.mood != XuanCatMood.SLEEPING
            },
            onProgress = { progress -> petPeekOutFraction = progress },
        )
        overlayWindow = XuanCatOverlayWindow(
            context = this,
            windowManager = wm,
            metrics = resources.displayMetrics,
        ) {
            TaiXuTheme {
                val state = currentState
                if (effectiveIslandMode(currentConfig, state)) {
                    TaiXuXuanCatIslandPill(
                        state = state,
                        expanded = islandExpanded,
                        onToggleExpanded = { islandExpanded = !islandExpanded },
                        onPet = ::triggerPetting,
                        onOpenApp = ::openMainApp,
                        onOpenFloatingChat = ::openFloatingChat,
                        onStopTask = ::stopActiveTasks,
                    )
                } else {
                    TaiXuXuanCatPetBadge(
                        state = state,
                        dockedOnLeft = petDockedOnLeft,
                        peekHidden = petPeekHidden,
                        showQuickMenu = petQuickMenu,
                        onTap = ::onPetTapped,
                        onPet = ::triggerPetting,
                        onOpenApp = ::openMainApp,
                        onOpenFloatingChat = ::openFloatingChat,
                        onDragBy = { dx, dy -> dragPetBy(dx, dy) },
                        onDragEnd = ::snapPetToEdge,
                        peekOutFraction = petPeekOutFraction,
                        idleDimEnabled = currentConfig.idleDimEnabled,
                    )
                }
            }
        }
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PET) {
            triggerPetting()
        }
        return START_NOT_STICKY
    }

    private fun observeState() {
        val agentTuple = combine(
            harnessLoop.running,
            harnessLoop.thinkingLive,
            harnessLoop.status,
            ::Triple,
        )
        val signalTuple = combine(
            voiceController.snapshot,
            pettingFlow,
            approvalRepository.allPending.map { it.size },
            ::Triple,
        )
        serviceScope.launch {
            combine(
                xuanCatPrefs.config,
                hud.session,
                agentTuple,
                signalTuple,
            ) { config, session, agent, signals ->
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val (vad, petting, pendingCount) = signals
                val resolved = resolveXuanCatState(
                    workflowActive = session?.active == true,
                    workflowPhaseName = session?.phase?.name,
                    workflowStepLabel = session?.stepLabel,
                    workflowOverlayVisible = session?.overlayVisible ?: true,
                    agentRunning = agent.first,
                    agentThinking = agent.second,
                    agentStatus = agent.third,
                    vadSpeaking = vad.speaking,
                    pettingBoost = petting,
                    hideDuringCapture = config.hideDuringCapture,
                    hourOfDay = hour,
                    pendingApprovalsCount = pendingCount,
                    isOverlay = true,
                )
                Triple(config, resolved, pendingCount)
            }.collect { (config, state, pendingCount) ->
                val prevState = previousState
                val prevApprovals = previousPendingApprovals
                previousState = state
                previousPendingApprovals = pendingCount
                currentConfig = config
                currentState = state
                if (!config.overlayEnabled || !Settings.canDrawOverlays(this@XuanCatOverlayService)) {
                    stopSelf()
                    return@collect
                }
                maybeAlertResult(config, prevState, state, prevApprovals, pendingCount)
                val island = effectiveIslandMode(config, state)
                val modeChanged = overlayWindow?.syncVisibilityAndMode(
                    shouldShow = config.overlayEnabled && !state.hiddenForCapture,
                    islandMode = island,
                ) ?: false
                if (modeChanged || island || !config.edgePeekEnabled || !petPeekHidden) {
                    if (island) {
                        petQuickMenu = false
                        autoHideJob?.cancel()
                        edgePeek.stop()
                    } else if (petPeekHidden && config.edgePeekEnabled && !state.active && state.mood != XuanCatMood.SLEEPING) {
                        edgePeek.keepUp()
                    } else {
                        edgePeek.stop()
                    }
                }
                if (modeChanged && !island) {
                    schedulePetAutoHide()
                }
            }
        }
    }

    private fun maybeAlertResult(
        config: XuanCatConfig,
        prevState: XuanCatState?,
        state: XuanCatState,
        prevApprovals: Int,
        pendingCount: Int,
    ) {
        if (!config.resultAlertEnabled || state.hiddenForCapture) return
        val alertKind = when {
            pendingCount > prevApprovals -> XuanCatOverlayAlert.Kind.APPROVAL
            prevState?.active == true && !state.active && state.mood == XuanCatMood.HAPPY ->
                XuanCatOverlayAlert.Kind.DONE
            prevState?.active == true && !state.active && state.mood == XuanCatMood.ALERT ->
                XuanCatOverlayAlert.Kind.FAILED
            else -> null
        } ?: return
        petPeekHidden = false
        edgePeek.stop()
        XuanCatOverlayAlert.vibrate(this, alertKind)
        if (!effectiveIslandMode(config, state)) schedulePetAutoHide()
    }

    private fun effectiveIslandMode(config: XuanCatConfig, state: XuanCatState): Boolean = when (config.displayMode) {
        XuanCatDisplayMode.ISLAND -> true
        XuanCatDisplayMode.PET -> false
        XuanCatDisplayMode.BOTH -> state.active || state.mood == XuanCatMood.ALERT || state.mood == XuanCatMood.HAPPY
    }

    private fun dragPetBy(dx: Float, dy: Float) {
        if (effectiveIslandMode(currentConfig, currentState)) return
        autoHideJob?.cancel()
        edgePeek.stop()
        petPeekHidden = false
        petQuickMenu = false
        overlayWindow?.dragPetBy(dx, dy)
    }

    private fun snapPetToEdge() {
        petDockedOnLeft = overlayWindow?.snapPetToEdge() ?: petDockedOnLeft
        schedulePetAutoHide()
    }

    private fun onPetTapped() {
        if (petPeekHidden) {
            edgePeek.stop()
            petPeekHidden = false
            schedulePetAutoHide()
        } else {
            petQuickMenu = !petQuickMenu
            if (!petQuickMenu) schedulePetAutoHide() else autoHideJob?.cancel()
        }
    }

    private fun schedulePetAutoHide() {
        autoHideJob?.cancel()
        if (!currentConfig.idleDimEnabled && !currentConfig.edgePeekEnabled) {
            petPeekHidden = false
            edgePeek.stop()
            return
        }
        autoHideJob = serviceScope.launch {
            delay(6_000L)
            if (!petQuickMenu && !currentState.active) {
                petPeekHidden = true
                if (currentConfig.edgePeekEnabled && currentState.mood != XuanCatMood.SLEEPING) {
                    edgePeek.keepUp()
                }
            }
        }
    }

    private fun triggerPetting() {
        edgePeek.stop()
        petPeekHidden = false
        petJob?.cancel()
        pettingFlow.value = true
        petJob = serviceScope.launch {
            delay(2_400L)
            pettingFlow.value = false
            if (!effectiveIslandMode(currentConfig, currentState)) {
                schedulePetAutoHide()
            }
        }
    }

    private fun openMainApp() {
        islandExpanded = false
        petQuickMenu = false
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                },
            )
        }
    }

    private fun openFloatingChat() {
        islandExpanded = false
        petQuickMenu = false
        if (Settings.canDrawOverlays(this)) {
            FloatingChatService.start(this)
        }
    }

    private fun stopActiveTasks() {
        hud.requestStop()
        if (harnessLoop.running.value) {
            harnessLoop.cancel()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::edgePeek.isInitialized) edgePeek.stop()
        autoHideJob?.cancel()
        petJob?.cancel()
        pettingFlow.value = false
        overlayWindow?.destroy()
        overlayWindow = null
        serviceScope.cancel()
    }

    companion object {
        const val ACTION_PET = "top.wkbin.taixu.action.XUAN_CAT_PET"
        private val pettingFlow = MutableStateFlow(false)
    }
}
