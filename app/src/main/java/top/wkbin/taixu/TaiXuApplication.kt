package top.wkbin.taixu

import android.annotation.SuppressLint
import android.app.Application
import android.content.ComponentCallbacks2
import android.database.CursorWindow
import android.util.Log
import androidx.work.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.factory.KoinWorkerFactory
import org.koin.core.context.startKoin
import top.wkbin.taixu.bot.BotSchedulePlanner
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.CrashGuard
import top.wkbin.taixu.core.common.logging.CrashReporter
import top.wkbin.taixu.core.common.memory.MemoryWatchdog
import top.wkbin.taixu.core.database.AgentSkillRepository
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.datastore.AppStatsPreferences
import top.wkbin.taixu.core.network.AndroidNetworkChangeBridge
import top.wkbin.taixu.di.taiXuModule
import top.wkbin.taixu.harness.HarnessLoop
import top.wkbin.taixu.harness.agent.AgentMcpBootstrap
import top.wkbin.taixu.harness.bot.BotAssignmentRuntime
import top.wkbin.taixu.harness.bot.BotAssignmentTracker
import top.wkbin.taixu.harness.bot.memory.BotMemoryTurnObserver
import top.wkbin.taixu.harness.browser.BrowserMcpBootstrap
import top.wkbin.taixu.harness.groupchat.GroupChatDispatcher
import top.wkbin.taixu.harness.model.ModelsDevUpdater
import top.wkbin.taixu.harness.projection.SessionMessageProjector
import top.wkbin.taixu.harness.session.SessionTreeStore
import top.wkbin.taixu.harness.skill.PhoneAppVersionResolverRegistry
import top.wkbin.taixu.harness.workflow.WorkflowRunManager
import top.wkbin.taixu.runtime.BackgroundAudioKeepAlive
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.notice.NoticeInboxCenter
import top.wkbin.taixu.runtime.prefetch.SandboxBootPrefetcher
import top.wkbin.taixu.runtime.reminder.ReminderCenter
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.service.AgentForegroundService
import top.wkbin.taixu.service.NOTIFIABLE_AGENT_STATES
import top.wkbin.taixu.service.WorkflowForegroundService
import top.wkbin.taixu.workflow.AppForegroundTracker
import top.wkbin.taixu.workflow.WorkflowApprovalNotifier
import top.wkbin.taixu.workflow.WorkflowRunUiController
class TaiXuApplication : Application(), Configuration.Provider {

    companion object {
        private const val TAG = "TaiXuApp"
    }
    val crashReporter: CrashReporter by inject()

    // WorkManager 按需初始化 + KoinWorkerFactory：定时计划 Worker 靠它注入
    // harness 单例（WorkflowRunManager / WorkflowScheduleRepository）
    private val workerFactory: KoinWorkerFactory by lazy { KoinWorkerFactory() }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    // 启动性能：HarnessLoop / Room 仓储的构造图很重（DAO、DataStore、Agent 引擎全家桶），
    // eager 注入会拖慢第一帧。改为 Kotlin Lazy，把实际构建推迟到首个 IO 协程内。
    val harnessLoopLazy: Lazy<HarnessLoop> = inject()
    val workflowRunManagerLazy: Lazy<WorkflowRunManager> = inject()
    val workflowRunUiController: WorkflowRunUiController by inject()
    val workflowApprovalNotifier: WorkflowApprovalNotifier by inject()
    val appForegroundTracker: AppForegroundTracker by inject()
    val appStatsPreferences: AppStatsPreferences by inject()
    val agentSkillRepositoryLazy: Lazy<AgentSkillRepository> = inject()
    val mcpServerRepositoryLazy: Lazy<McpServerRepository> = inject()
    val pathManagerLazy: Lazy<RuntimePathManager> = inject()
    val privilegeManager: PrivilegeManager by inject()
    val browserMcpBootstrap: BrowserMcpBootstrap by inject()
    val agentMcpBootstrap: AgentMcpBootstrap by inject()
    val botSchedulePlannerLazy: Lazy<BotSchedulePlanner> = inject()
    private val botAssignmentRuntimeLazy: Lazy<BotAssignmentRuntime> = inject()
    private val groupChatDispatcherLazy: Lazy<GroupChatDispatcher> = inject()
    private val botAssignmentTrackerLazy: Lazy<BotAssignmentTracker> = inject()
    private val botMemoryTurnObserverLazy: Lazy<BotMemoryTurnObserver> = inject()
    private val modelsDevUpdaterLazy: Lazy<ModelsDevUpdater> = inject()

    private val appLoggerLazy: Lazy<AppLogger> = inject()
    private val virtualDisplayCoordinatorLazy: Lazy<VirtualDisplayCoordinator> = inject()
    private val sessionTreeStoreLazy: Lazy<SessionTreeStore> = inject()
    private val sessionMessageProjectorLazy: Lazy<SessionMessageProjector> = inject()
    private val networkChangeBridgeLazy: Lazy<AndroidNetworkChangeBridge> = inject()
    private val bootPrefetcherLazy: Lazy<SandboxBootPrefetcher> = inject()

    /**
     * 内存水位哨兵：低频采样堆水位，越过 85% 时先释放"可再生数据"（视频等待缓冲等）
     * 并写运行日志留痕，把慢性内存增长拦截在 OOM 闪退之前。释放钩子必须是丢了能自动重建的数据。
     */
    private val memoryWatchdog = MemoryWatchdog(log = { message -> appLoggerLazy.value.w(message) })

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        if (android.os.Process.isIsolated()) return
        startKoin {
            allowOverride(false)
            androidContext(this@TaiXuApplication)
            modules(taiXuModule)
        }
        PhoneAppVersionResolverRegistry.install(this)
        BackgroundAudioKeepAlive.initialize(this)
        NoticeInboxCenter.initialize(this)
        ReminderCenter.initialize(this)
        configureCursorWindowSize()
        crashReporter.install()
        recoverPendingDataBackup()
        migrateLegacyAttachments()
        installMemoryWatchdog()
        appScope.launch(Dispatchers.IO) {
            // 在 IO 线程检查崩溃循环（避免主线程同步 Binder IPC 与读取 ANR 轨迹文件）
            val crashLoopSafeMode = runCatching { CrashGuard.inspectOnStartup(this@TaiXuApplication) }.getOrDefault(false)
            if (crashLoopSafeMode) {
                Log.w(TAG, "检测到短时间内连续崩溃，已进入安全模式：跳过后台自动启动与中断恢复")
            }
            // 并发执行互不依赖的启动任务（crash 导出 / 特权恢复 / 浏览器 MCP bootstrap /
            // 技能入库 / MCP 预设入库），单任务失败不拖垮其他任务。
            coroutineScope {
                // 上一次未捕获崩溃会先落在应用私有目录；下次启动后复制到公共下载目录，
                // 方便测试用户直接从 Download/TaiXu/crash-reports 取出并反馈。
                launch { runCatching { crashReporter.exportPendingReports() } }
                launch { runCatching { privilegeManager.reconcilePersistedMode() } }
                // 启动进程内 MCP HTTP server（loopback 127.0.0.1:8787）供 harness / 外部 IDE 接入浏览器工具
                launch { runCatching { browserMcpBootstrap.bootstrap() } }
                // 被控端：默认关闭，仅按偏好启用；start() 内部自持协程监听偏好，改配置无需重启 App
                if (!crashLoopSafeMode) {
                    launch { runCatching { agentMcpBootstrap.start() } }
                }
                launch {
                    runCatching {
                        val skillRepository = agentSkillRepositoryLazy.value
                        skillRepository.ensureInitialized()
                        // 批量自动发现：把 aicode 等工具的 skills 目录整体复制到
                        // attachments/skills 或工作区 skills 目录后，重启即可全部导入；
                        // 按 resourcePath 去重，重复扫描安全。
                        val pathManager = pathManagerLazy.value
                        val imported = skillRepository.syncFromDirectories(
                            AgentSkillRepository.standardScanRoots(
                                attachmentsDir = pathManager.attachmentsDir,
                                workspaceDir = pathManager.workspaceDir,
                            )
                        )
                        if (imported.isNotEmpty()) {
                            Log.i(TAG, "Skill 目录自动发现并导入 ${imported.size} 个：${imported.joinToString { it.name }}")
                        }
                    }
                }
                launch { runCatching { mcpServerRepositoryLazy.value.ensureInitialized() } }
                // 上次进程被杀时仍在 RUNNING 的委派无法恢复执行，收敛为失败以免工作面板永久转圈。
                launch { runCatching { botAssignmentTrackerLazy.value.recoverOrphaned() } }
                // models.dev 模型目录：先装本地快照供元数据查询，过期后再联网刷新（失败静默）
                launch { runCatching { modelsDevUpdaterLazy.value.start() } }
                // 默认网络切换哨兵：Wi-Fi <-> 蜂窝切换时主动中断陈旧 LLM 连接，避免阻塞数分钟读超时
                launch { runCatching { networkChangeBridgeLazy.value.start() } }
                // 沙箱热点文件页缓存预热：后台异步预读 PRoot / 动态链接器 / bash，不阻塞主线程与首帧
                launch { runCatching { bootPrefetcherLazy.value.prefetchInstalledDistros() } }
                // 离线闹钟提醒恢复：补发关机/重开机期间错过的到期提醒，并重新注册未来闹钟
                launch { runCatching { ReminderCenter.recoverAfterBoot(this@TaiXuApplication) } }
            }
            appStatsPreferences.incrementLaunchCount()
            // Bot 定时排期：进程重启后收敛旧唤醒链，只保留最近一次触发。
            if (!crashLoopSafeMode) {
                launch { runCatching { botSchedulePlannerLazy.value.start() } }
            }
            // 时序门：上面的任务全部就绪后才构造 HarnessLoop——
            //  1) MCP 预设已入库：McpManager 预热（构造时触发）能读到完整 server 列表，
            //     否则首启预热读到空表，第一轮对话缺工具；
            //  2) 浏览器 HTTP server 已监听 + 引擎已注册：内置 browser server 的自环发现
            //     不会撞"连接拒绝 → 5 分钟冷却"；
            //  3) 构造不再由前台服务监听协程在主线程提前触发（重 依赖图主线程构造即启动 jank，
            //     且预热时机不受控）。即使页面抢先注入触发构造，预热失败也按轮自愈，此处只是尽量保证顺序。
            val harnessLoop = harnessLoopLazy.value
            // Agent 开始执行时拉起前台服务，保证后台存活 + 通知进度；结束后由服务发带回复框的通知。
            // 并入本协程：构造完成后才开始监听，不再单独开协程抢构造。
            launch {
                harnessLoop.sessionRunStates.map { states ->
                    states.filterValues { it in NOTIFIABLE_AGENT_STATES }.keys
                }.distinctUntilChanged().collectLatest { active ->
                    if (active.isNotEmpty()) {
                        runCatching { AgentForegroundService.start(this@TaiXuApplication) }
                    }
                }
            }
            // 进程被杀后重启时，先按 operation replay policy 修复中断检查点，再续跑已
            // 获得 autoResume 授权且仍有尝试预算的 durable task。等待审批的任务保持冻结，
            // 不可重放工具只写中断结果，绝不自动再次产生副作用。
            if (!crashLoopSafeMode) {
                runCatching {
                    val recovered = harnessLoop.recoverAllInterruptedSessions()
                    if (recovered > 0) {
                        Log.i(TAG, "已恢复 $recovered 个被中断的 Agent 会话/任务")
                    }
                }.onFailure {
                    Log.w(TAG, "恢复中断会话失败", it)
                }
                runCatching { botAssignmentRuntimeLazy.value.start() }
                    .onFailure { Log.w(TAG, "恢复独立委派失败", it) }
                runCatching { groupChatDispatcherLazy.value.startDeliveryProcessing() }
                    .onFailure { Log.w(TAG, "恢复群消息分发失败", it) }
                runCatching { botMemoryTurnObserverLazy.value.start() }
                    .onFailure { Log.w(TAG, "启动 Bot 回合记忆复盘观察器失败", it) }
            }
            // 工作流后台化：启动对账（把进程死亡遗留的非终态运行标为已中断）+ 通知/HUD
            // 控制器 + FGS 联动。工作流 agent 会话由工作流体系自管，已在恢复中排除。
            val workflowRunManager = workflowRunManagerLazy.value
            appForegroundTracker.register(this@TaiXuApplication)
            launch {
                appForegroundTracker.inForeground.collectLatest { inForeground ->
                    BackgroundAudioKeepAlive.onForegroundChanged(inForeground)
                }
            }
            workflowRunUiController.start()
            workflowApprovalNotifier.start(this@TaiXuApplication)
            runCatching { workflowRunManager.reconcileInterruptedRuns() }
                .onFailure { Log.w(TAG, "工作流启动对账失败", it) }
            launch {
                workflowRunManager.running.collectLatest { running ->
                    if (running) {
                        runCatching { WorkflowForegroundService.start(this@TaiXuApplication) }
                    }
                }
            }
        }
    }

    override fun onTerminate() {
        if (networkChangeBridgeLazy.isInitialized()) networkChangeBridgeLazy.value.stop()
        memoryWatchdog.stop()
        appScope.cancel()
        super.onTerminate()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            trimRegenerableCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        trimRegenerableCaches()
    }

    private fun trimRegenerableCaches() {
        if (virtualDisplayCoordinatorLazy.isInitialized()) virtualDisplayCoordinatorLazy.value.trimVideoBuffers()
        if (sessionTreeStoreLazy.isInitialized()) sessionTreeStoreLazy.value.trimMemory()
        if (sessionMessageProjectorLazy.isInitialized()) sessionMessageProjectorLazy.value.trimMemory()
    }

    /** Retry after notification permission is granted, without forcing early Harness construction. */
    fun refreshAgentNotifications() {
        if (harnessLoopLazy.isInitialized() && harnessLoopLazy.value.sessionRunStates.value.values.any {
                it in NOTIFIABLE_AGENT_STATES
            }) AgentForegroundService.start(this)
    }

    /**
     * 🌟 内存水位哨兵装配：注册"可再生数据"释放钩子并启动低频采样（30s 一次，85% 触发）。
     * 钩子仅在对应单例已初始化时触发，避免在低内存紧急态反而因懒加载新建对象。
     */
    private fun installMemoryWatchdog() {
        memoryWatchdog.registerReleaser("shower-video-pending-frames") {
            if (virtualDisplayCoordinatorLazy.isInitialized()) virtualDisplayCoordinatorLazy.value.trimVideoBuffers()
        }
        memoryWatchdog.registerReleaser("session-tree-decoded-branches") {
            if (sessionTreeStoreLazy.isInitialized()) sessionTreeStoreLazy.value.trimMemory()
        }
        memoryWatchdog.registerReleaser("session-live-background-flows") {
            if (sessionMessageProjectorLazy.isInitialized()) sessionMessageProjectorLazy.value.trimMemory()
        }
        memoryWatchdog.start()
    }

    /**
     * 🌟 全局 CursorWindow 缓冲扩容：将 Android SQLite 原生游标窗口由默认 2MB 扩容至 100MB，
     * 彻底解决已有会话中超大单行记录在 Room 查询时报 `Row too big to fit into CursorWindow` 的问题。
     */
    @SuppressLint("DiscouragedPrivateApi")
    private fun configureCursorWindowSize() {
        runCatching {
            val field = CursorWindow::class.java.getDeclaredField("sCursorWindowSize")
            field.isAccessible = true
            field.set(null, 100 * 1024 * 1024) // 100MB
        }.onFailure {
            Log.w(TAG, "Failed to configure CursorWindow size", it)
        }
    }
}
