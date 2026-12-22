package top.wkbin.taixu.runtime.virtualdisplay

import android.content.Context
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import com.ai.assistance.showerclient.ShowerBinderRegistry
import com.ai.assistance.showerclient.ShowerController
import com.ai.assistance.showerclient.ShowerEnvironment
import com.ai.assistance.showerclient.ShowerLogSink
import com.ai.assistance.showerclient.ShowerServerManager
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.runtime.apps.installedAppNames
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

    /** 虚拟屏能力门面（多会话版）：管理 ShowerController、截图、静音账本与窗口生命周期。 */
class VirtualDisplayCoordinator(
    private val context: Context,
    privilegeManager: PrivilegeManager,
    private val logger: AppLogger,
    private val accessibilityEnabler: top.wkbin.taixu.runtime.gui.GuiAccessibilityEnabler? = null,
    private val twinPhonePreferences: top.wkbin.taixu.core.datastore.TwinPhonePreferences? = null,
) {

    private val sessions = ConcurrentHashMap<String, ShowerController>()
    private val lastLaunchedPackages = ConcurrentHashMap<String, String>()
    private val creationFailures = ConcurrentHashMap<String, String>()
    val phoneTasks = PhoneTaskRegistry()
    private val lifecycleMutex = Mutex()
    private val phoneTaskUi = PhoneTaskPublisher(context.applicationContext, phoneTasks)
    private val cleanupRetry = VirtualDisplayCleanupRetry<ShowerController>(logger) { it.shutdown() }
    private val screencap = VirtualDisplayScreencap(context.applicationContext, logger) { getDisplayId(it) }
    private val orphanMutesRestored = java.util.concurrent.atomic.AtomicBoolean(false)
    private val audioMuter = VirtualDisplayAudioMuter(
        ownPackageName = context.packageName,
        ledgerFile = java.io.File(context.filesDir, "vd-audio-mute-ledger.json"),
        runShell = { cmd -> privilegeManager.executeShellCommand(cmd).let { if (it.exitCode == 0) it.stdout else null } },
        logger = logger,
    )

    init {
        ShowerEnvironment.shellRunner = TaixuShowerShellRunner(privilegeManager, logger)
        ShowerEnvironment.logSink = ShowerLogSink { priority, tag, message, throwable ->
            val text = "[Shower][$tag] $message"
            when { priority >= Log.ERROR -> logger.e(text, throwable); priority >= Log.WARN -> logger.w(text, throwable); else -> Unit }
        }
        phoneTaskUi.installBridge(); phoneTasks.onGuidanceResume = { sessionId -> resumePhoneTask(sessionId) }
    }

    /** shower-server Binder 是否已就绪（收到 SHOWER_BINDER_READY 广播且未死亡） */
    val isServerReady: Boolean
        get() = ShowerBinderRegistry.hasAliveService()

    /** 当前活跃会话 ID 集合 */
    val activeSessionIds: Set<String>
        get() = sessions.keys.toSet()

    /** 取指定会话的 controller（不存在则创建，仅持有本地状态，不触发 server 交互） */
    fun controller(sessionId: String): ShowerController =
        sessions.getOrPut(sessionId) { ShowerController() }

    /** 指定会话当前虚拟屏 displayId（未创建为 null） */
    fun getDisplayId(sessionId: String): Int? = sessions[sessionId]?.getDisplayId()

    fun creationFailure(sessionId: String): String =
        "虚拟屏创建失败（session=$sessionId）：" +
            (creationFailures[sessionId] ?: "请查看 runtime.log 中的 [Shower] 日志")

    /** 指定会话的视频流尺寸（未创建或未收到流为 null） */
    fun getVideoSize(sessionId: String): Pair<Int, Int>? = sessions[sessionId]?.getVideoSize()

    /**
     * 确保 shower-server 已启动，并为指定会话创建/复用一块与主屏同尺寸同密度的虚拟屏。
     *
     * 预览直挂 Surface（[ShowerController.setDisplaySurface]），不建 H.264 管线。
     * [bitrateKbps] 仅为旧调用方保留，服务端已忽略。
     *
     * @return 虚拟屏 displayId；server 启动失败或建屏失败返回 null
     */
    suspend fun ensureVirtualDisplay(
        sessionId: String = DEFAULT_SESSION_ID,
        bitrateKbps: Int? = null,
    ): Int? = lifecycleMutex.withLock {
        ensureDisplayLocked(sessionId, bitrateKbps)
    }

    private suspend fun ensureDisplayLocked(sessionId: String, bitrateKbps: Int?): Int? {
        if (!orphanMutesRestored.get()) {
            val done = runCatching { audioMuter.restoreOrphanedMutes(); !audioMuter.hasPendingLedgerEntries() }.getOrDefault(false)
            if (done) orphanMutesRestored.set(true)
        }
        if (twinPhonePreferences?.isVirtualDisplayEnabled() == false) {
            creationFailures[sessionId] = "虚拟屏分身已在设置中禁用；请前往设置 → 手机操作模型启用"
            return null
        }
        // 手机任务全局单飞期间禁止另建 VD，避免双屏抢 Surface 黑屏。
        val owner = phoneTasks.activeSession()
        if (owner != null && owner != sessionId) {
            creationFailures[sessionId] =
                "手机任务占用中（session=$owner），全局同时只能一块虚拟屏"
            logger.w(creationFailure(sessionId))
            return null
        }
        creationFailures.remove(sessionId)
        if (!cleanupRetry.retryPending(sessionId)) {
            creationFailures[sessionId] = "上次虚拟屏回收尚未确认释放，本次已跳过新建以避免叠屏；可稍后重试"
            logger.w(creationFailure(sessionId))
            return null
        }
        val controller = controller(sessionId)
        if (!ShowerServerManager.ensureServerStarted(context) { creationFailures[sessionId] = it }) {
            logger.w(creationFailure(sessionId))
            return null
        }
        // Application 的 displayMetrics 在分屏/折叠屏上常常不是物理屏尺寸。
        val metrics = realDisplayMetrics()
        val ok = controller.ensureDisplay(
            context = context,
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            dpi = metrics.densityDpi,
            bitrateKbps = bitrateKbps,
        )
        if (!ok) {
            val detail = controller.getLastEnsureFailure()
            if (!detail.isNullOrBlank()) {
                creationFailures[sessionId] = detail
            }
            logger.w("虚拟屏创建失败（session=$sessionId，server 已启动）" +
                if (!detail.isNullOrBlank()) "：$detail" else "")
            return null
        }
        // 有活跃虚拟屏时拉起 SPECIAL_USE FGS 保活后台显示。
        TwinDisplayKeepAlive.start(context)
        creationFailures.remove(sessionId)
        val displayId = controller.getDisplayId()
        displayId?.let { id -> VirtualDisplayOrientationSync.fullscreenModeCommand(id)?.let { cmd -> runCatching { ShowerEnvironment.shellRunner?.run(cmd, com.ai.assistance.showerclient.ShellIdentity.SHELL) } } }
        return displayId
    }

    /** 已安装应用的包名和应用名，供手机操作模型把「微信」解析成包名。 */
    fun installedApps(): List<Pair<String, String>> = installedAppNames(context)

    /** 在指定会话的虚拟屏上以 shell 身份启动第三方应用（需 Shizuku/Root；普通 App 无法做到） */
    suspend fun launchApp(sessionId: String = DEFAULT_SESSION_ID, packageName: String): Boolean {
        val external = isExternalAppPackage(packageName)
        if (external) runCatching { audioMuter.muteForSession(sessionId, packageName) }
        var ok = false
        return try {
            ok = controller(sessionId).launchApp(packageName)
            if (ok && external) lastLaunchedPackages[sessionId] = packageName.trim()
            ok
        } finally {
            if (!ok && external) runCatching { audioMuter.releasePackage(sessionId, packageName) }
        }
    }

    /**
     * 将虚拟屏当前正在运行的应用拉回真机主屏继续操作（对齐 Twoyi 0.7.5「到主屏继续」）。
     * 若正在执行分身任务，自动切换为接管暂停态，方便用户在主屏完成支付/验证后点「继续」。
     */
    suspend fun bringCurrentAppToMainDisplay(sessionId: String = DEFAULT_SESSION_ID): Result<String> {
        val pkg = resolveForegroundAppPackage(sessionId)
            ?: return Result.failure(IllegalStateException("屏上没有能挪到主屏的应用"))
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return Result.failure(IllegalStateException("找不到应用「$pkg」的主屏启动入口"))
        val started = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val opts = android.app.ActivityOptions.makeBasic()
                    .setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
                context.startActivity(launchIntent, opts.toBundle())
            } else {
                context.startActivity(launchIntent)
            }
        }
        return started.map {
            runCatching { audioMuter.releasePackage(sessionId, pkg) }
            if (phoneTasks.activeSession() == sessionId) { takeOverPhoneTask(sessionId, "已切到主屏继续") }
            pkg
        }
    }

    suspend fun resolveForegroundAppPackage(sessionId: String): String? {
        val treePkg = runCatching { observeDisplayTree(sessionId, onlyInteractive = false)?.packageName }.getOrNull()
        if (isExternalAppPackage(treePkg)) return treePkg!!.trim()
        val remembered = lastLaunchedPackages[sessionId]
        if (isExternalAppPackage(remembered)) return remembered
        return null
    }

    private fun isExternalAppPackage(pkg: String?): Boolean {
        val trimmed = pkg?.trim().orEmpty()
        return trimmed.isNotEmpty() &&
            trimmed != context.packageName &&
            trimmed != "com.android.systemui" &&
            !trimmed.contains("launcher", ignoreCase = true)
    }

    /** 向虚拟屏注入按键（如系统返回 KEYCODE_BACK）。 */
    suspend fun injectKey(sessionId: String = DEFAULT_SESSION_ID, keyCode: Int): Boolean =
        controller(sessionId).key(keyCode)

    /**
     * 空 VirtualDisplay 合成结果是纯黑；打开「手机」预览时先往该屏丢一个桌面/设置，
     * 避免 setDisplaySurface 成功仍看起来像黑屏。
     */
    suspend fun warmDisplayContent(sessionId: String = DEFAULT_SESSION_ID): Boolean {
        if (controller(sessionId).getDisplayId() == null) return false
        for (pkg in resolveVirtualDisplayWarmPackages(context)) {
            if (launchApp(sessionId, pkg)) {
                logger.w("虚拟屏预热已启动 session=$sessionId pkg=$pkg")
                return true
            }
            logger.w("虚拟屏预热候选失败 session=$sessionId pkg=$pkg")
        }
        return false
    }

    /** 整屏截图：优先 PixelCopy，再 screencap，最后 Binder（避免大图撑爆 1MB 事务）。 */
    suspend fun requestScreenshot(
        sessionId: String = DEFAULT_SESSION_ID,
        timeoutMs: Long = SCREENSHOT_TIMEOUT_MS,
    ): ByteArray? = withContext(Dispatchers.IO) {
        VirtualDisplayFrameCaptures.capture(sessionId)?.let { return@withContext it }
        screencapToBytes(sessionId)?.let { return@withContext it }
        logger.w("虚拟屏截图回退 Binder 通道（session=$sessionId）")
        controller(sessionId).requestScreenshot(timeoutMs)
    }

    /**
     * 读取分身虚拟屏的内存级无障碍节点树（Android 11+ `windowsOnAllDisplays`）：
     * 特权模式下若无障碍服务尚未启用会自动尝试静默授权；不可用或空白画面返回 null。
     */
    suspend fun observeDisplayTree(
        sessionId: String = DEFAULT_SESSION_ID,
        onlyInteractive: Boolean = true,
    ): top.wkbin.taixu.runtime.gui.ScreenObservation? = withContext(Dispatchers.IO) {
        val displayId = getDisplayId(sessionId) ?: return@withContext null
        if (!top.wkbin.taixu.runtime.gui.AccessibilityGestureBridge.isAvailable()) {
            runCatching { accessibilityEnabler?.ensureEnabled() }
        }
        top.wkbin.taixu.runtime.gui.TaiXuGuiAccessibilityService.observeDisplay(displayId, onlyInteractive)
    }

    /** shell screencap：先逻辑 id，再物理 id（见 [VirtualDisplayScreencap]）。 */
    private suspend fun screencapToBytes(sessionId: String): ByteArray? {
        val runner = ShowerEnvironment.shellRunner ?: return null
        return screencap.capture(sessionId, runner)
    }

    /** 打开分身 Tab + 发进度通知；不再弹半透明 Overlay 视频窗。 */
    @Suppress("UNUSED_PARAMETER")
    fun reveal(
        sessionId: String = DEFAULT_SESSION_ID,
        step: String,
        minimized: Boolean = false,
    ): String? {
        TwinPhonePresence.requestOpen()
        publishPhoneTaskProgress(step)
        hideOverlay()
        return null
    }

    /** 任务步骤进度（通知 + 分身页状态流）。 */
    fun setOverlayStep(step: String) = publishPhoneTaskProgress(step)

    fun setPhoneTaskTitle(title: String?) = phoneTaskUi.setTaskTitle(title)

    fun publishPhoneTaskProgress(step: String, stepIndex: Int = 0) =
        phoneTaskUi.progress(step, stepIndex)

    fun publishPhoneTaskPaused(
        sessionId: String = DEFAULT_SESSION_ID,
        step: String = "人工操作中 · 任务已暂停",
    ) = phoneTaskUi.paused(sessionId, step)

    fun takeOverPhoneTask(
        sessionId: String = DEFAULT_SESSION_ID,
        step: String = "你正在操作 · 接管中",
    ) = phoneTaskUi.takeOver(sessionId, step)

    fun publishPhoneTaskNeed(
        step: String,
        sessionId: String = DEFAULT_SESSION_ID,
    ) = phoneTaskUi.need(step, sessionId)

    fun publishPhoneTaskHandoff(
        sessionId: String = DEFAULT_SESSION_ID,
        step: String,
    ) {
        phoneTasks.requestHandoff(sessionId, PhoneTaskWaitMode.HANDOFF)
        phoneTaskUi.handoff(sessionId, step)
    }

    fun publishPhoneTaskConfirm(
        sessionId: String = DEFAULT_SESSION_ID,
        step: String,
    ) {
        phoneTasks.requestHandoff(sessionId, PhoneTaskWaitMode.CONFIRM)
        phoneTaskUi.confirm(sessionId, step)
    }

    fun publishPhoneTaskResult(step: String, success: Boolean, cancelled: Boolean = false) =
        phoneTaskUi.result(step, success, cancelled)

    fun resumePhoneTask(sessionId: String = DEFAULT_SESSION_ID) = phoneTaskUi.resume(sessionId)

    fun cancelPhoneTask(sessionId: String = DEFAULT_SESSION_ID) = phoneTaskUi.cancel(sessionId)

    /** 显式「显示画面」：打开分身 Tab，不叠 Overlay 黑窗。 */
    @Suppress("UNUSED_PARAMETER")
    fun showOverlay(sessionId: String = DEFAULT_SESSION_ID): Boolean {
        TwinPhonePresence.requestOpen()
        publishPhoneTaskProgress("分身画面")
        hideOverlay()
        return true
    }

    @Suppress("UNUSED_PARAMETER")
    fun showOverlayMinimized(sessionId: String = DEFAULT_SESSION_ID): Boolean {
        publishPhoneTaskProgress(VirtualDisplayHud.step.value)
        hideOverlay()
        return true
    }

    fun minimizeOverlay() {
        hideOverlay()
    }

    fun expandOverlay() {
        TwinPhonePresence.requestOpen()
        hideOverlay()
    }

    /** 隐藏遗留 Overlay 悬浮窗（未显示时为幂等空操作）。 */
    fun hideOverlay() {
        VirtualDisplayHud.hide()
    }

    /**
     * 销毁指定会话的虚拟屏并释放本地状态；server 进程由其空闲看护（15s 无客户端）自行退出。
     */
    suspend fun closeSession(sessionId: String) {
        phoneTasks.cancel(sessionId); runCatching { audioMuter.restoreSession(sessionId) }
        lifecycleMutex.withLock { closeSessionLocked(sessionId) }
    }

    private fun closeSessionLocked(sessionId: String) {
        creationFailures.remove(sessionId)
        lastLaunchedPackages.remove(sessionId)
        if (VirtualDisplayHud.showingSessionId == sessionId) {
            hideOverlay()
        }
        val controller = sessions.remove(sessionId) ?: return
        runCatching { controller.shutdown() }.onFailure {
            logger.w("关闭虚拟屏会话失败，已加入延迟回收队列 (session=$sessionId): ${it.message}")
            cleanupRetry.recordFailedCleanup(sessionId, controller)
        }
        if (sessions.isEmpty()) {
            TwinDisplayKeepAlive.stop(context)
            phoneTaskUi.cancelAllNotifications()
        }
    }

    /** 关闭全部会话（App 退出或工作流整体结束时使用） */
    suspend fun closeAllSessions() {
        for (sessionId in sessions.keys.toList()) {
            closeSession(sessionId)
        }
    }

    /** 旧 H.264 缓冲裁剪入口；直出 Surface 后无缓冲可裁，保留空实现以免调用方改签名。 */
    fun trimVideoBuffers() = Unit

    @Suppress("DEPRECATION")
    private fun realDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    companion object {
        const val DEFAULT_SESSION_ID = "default"
        private const val SCREENSHOT_TIMEOUT_MS = 3000L
    }
}
