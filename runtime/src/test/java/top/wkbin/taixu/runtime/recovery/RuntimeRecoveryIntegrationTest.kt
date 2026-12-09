package top.wkbin.taixu.runtime.recovery

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.common.result.ErrorCode
import top.wkbin.taixu.di.runtime.runtimeReliabilityModule
import top.wkbin.taixu.runtime.ElfInspector
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.RuntimeSafeModePolicy
import top.wkbin.taixu.runtime.RuntimeSafeModeTracker
import top.wkbin.taixu.runtime.SafeModeState
import top.wkbin.taixu.runtime.diagnostics.EvidenceKind
import top.wkbin.taixu.runtime.proot.ProotProcessOwnership
import top.wkbin.taixu.runtime.proot.ProotProcessReader
import top.wkbin.taixu.runtime.proot.ProotProcessReaper
import top.wkbin.taixu.runtime.proot.ProotProcessRecord
import top.wkbin.taixu.runtime.proot.ProotSignalSender
import top.wkbin.taixu.runtime.rootfs.RootfsValidator

class RuntimeRecoveryIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var baseDir: File
    private lateinit var pathManager: RuntimePathManager
    private lateinit var logger: AppLogger

    @Before
    fun setUp() {
        baseDir = tempFolder.newFolder("taixu-base")
        val context = TestContext(baseDir)
        logger = AppLogger(context, SensitiveDataRedactor { it })
        pathManager = RuntimePathManager(context, RootfsValidator(ElfInspector()))
        pathManager.ensureDirectories()
        pathManager.ensureDistroDirectories("ubuntu")
        File(pathManager.rootfsDir("ubuntu"), "etc/os-release").apply {
            parentFile?.mkdirs()
            writeText("ID=ubuntu\nVERSION_ID=\"24.04\"\n")
        }
        pathManager.metadataDir("ubuntu").mkdirs()
        pathManager.rootfsInstalledMarker("ubuntu").writeText("rootfs-version=24.04.1\nrootfs-digest=sha256:aaa\n")
    }

    @Test
    fun `preflight detects bootstrap hazards exempts home proxies and quarantines whitelist`() {
        val homeDir = pathManager.homeDir("ubuntu").apply { mkdirs() }
        val optDir = pathManager.taixuRootDir("ubuntu").apply { mkdirs() }
        val rootfs = pathManager.rootfsDir("ubuntu")

        // /root/.env 仅配置代理时不误报；加 NODE_OPTIONS 时命中
        File(homeDir, ".env").writeText("HTTP_PROXY=http://127.0.0.1:7890\nNODE_OPTIONS=--max-old-space-size=64\n")
        // /opt/taixu/.env 连代理也视为高风险全局环境变量
        File(optDir, ".env").writeText("HTTPS_PROXY=http://127.0.0.1:7890\n")
        File(homeDir, ".bashrc").writeText("export LD_PRELOAD=/tmp/bad.so\nexport PATH=/only/custom\nexit 1\n")

        val hazards = RuntimePreflightScanner.scan(rootfs, homeDir, optDir)
        assertEquals(setOf("/root/.env", "/opt/taixu/.env", "/root/.bashrc"), hazards.map { it.guestPath }.toSet())
        assertTrue(hazards.first { it.guestPath == "/root/.env" }.detail.contains("NODE_OPTIONS"))
        assertFalse(hazards.first { it.guestPath == "/root/.env" }.detail.contains("HTTP_PROXY"))

        // 非白名单路径不得被移动
        File(homeDir, "keep.txt").writeText("user-file")
        val res = RuntimePreflightScanner.quarantine(
            rootfsDir = rootfs,
            homeDir = homeDir,
            optDir = optDir,
            guestPaths = listOf("/root/.env", "/root/keep.txt", "/root/.bashrc"),
            stamp = "20261208",
        )
        assertNull(res.failure)
        assertEquals(2, res.moved.size)
        assertTrue(File(homeDir, "keep.txt").isFile)
        assertTrue(File(homeDir, ".env.taixu-off-20261208").isFile)
        assertTrue(File(homeDir, ".bashrc.taixu-off-20261208").isFile)
    }

    @Test
    fun `lkg snapshot store refuses safeMode overwrite and detects drift`() {
        val homeDir = pathManager.homeDir("ubuntu").apply { mkdirs() }
        File(homeDir, ".bashrc").writeText("export LANG=C.UTF-8\n")
        File(pathManager.taixuToolsDir("ubuntu"), "ripgrep").mkdirs()

        val lkgStore = RuntimeLkgSnapshotStore(pathManager)
        val pinned = lkgStore.pinIfHealthy("ubuntu", inSafeMode = false, nowMs = 10_000L)
        assertNotNull(pinned)
        assertEquals("ubuntu", pinned!!.osId)
        assertEquals("24.04", pinned.osVersionId)
        assertEquals(listOf("ripgrep"), pinned.installedTools)

        // SafeMode 下禁止覆盖健康基线
        File(homeDir, ".bashrc").writeText("export BROKEN=1\n")
        File(pathManager.taixuToolsDir("ubuntu"), "bad-plugin").mkdirs()
        assertNull(lkgStore.pinIfHealthy("ubuntu", inSafeMode = true, nowMs = 20_000L))
        assertEquals(10_000L, lkgStore.load("ubuntu")!!.recordedAtMs)

        val drift = lkgStore.diffAgainstLkg("ubuntu")!!
        assertTrue(drift.hasDrift)
        assertEquals(listOf("bad-plugin"), drift.addedTools)
        assertEquals(listOf("/root/.bashrc"), drift.modifiedProfiles)
    }

    @Test
    fun `coordinator integrates SafeMode evidence LKG pinning and live reap gating`() {
        val rootfs = pathManager.rootfsDir("ubuntu")
        val homeDir = pathManager.homeDir("ubuntu").apply { mkdirs() }
        File(homeDir, ".bashrc").writeText("export PATH=/broken\n")

        var prootAlive = true
        val fakeProc = object : ProotProcessReader, ProotSignalSender {
            override fun pids(): List<Int> = if (prootAlive) listOf(901) else emptyList()
            override fun uid(pid: Int): Int? = if (prootAlive && pid == 901) 1000 else null
            override fun stat(pid: Int): String = "901 (libproot.so) S 1 901 901 0 -1 0 0 0 0 0 0 0 0 20 0 1 0 555 0 0"
            override fun cmdline(pid: Int): String = "/app/libproot.so\u0000-r\u0000${rootfs.canonicalPath}"
            override fun environ(pid: Int): String = "${ProotProcessOwnership.ENV_MARKER}=${rootfs.canonicalPath}\u0000"
            override fun cwd(pid: Int): String = rootfs.canonicalPath
            override fun sendSignal(record: ProotProcessRecord, signal: Int, expectedUid: Int): Boolean {
                // 模拟 stubborn 进程拒绝退出，验证 prepareForBackendSwitch 安全拦截
                return false
            }
        }
        val stubbornReaper = ProotProcessReaper.forTesting(
            reader = fakeProc,
            signalSender = fakeProc,
            uidProvider = { 1000 },
            pidProvider = { 10 },
            deadlineMs = 1L,
            pollIntervalMs = 0L,
        )
        val tracker = RuntimeSafeModeTracker(File(pathManager.metadataDir, "safe-mode.json"))
        val lkgStore = RuntimeLkgSnapshotStore(pathManager)
        val coordinator = RuntimeRecoveryCoordinator(pathManager, tracker, lkgStore, stubbornReaper, logger)

        // SafeMode 状态变迁自动写入无内容诊断证据
        tracker.onProcessExited(exitCode = 1, outputTail = "taixu: fatal: boom", ready = false, nowMs = 1_000L)
        tracker.onProcessExited(exitCode = 1, outputTail = "taixu: fatal: boom", ready = false, nowMs = 2_000L)
        assertEquals(SafeModeState.ON, tracker.snapshot.value.state)

        // PRoot 未退出时，prepareForBackendSwitch 拒绝改动 .l2s
        val blocked = coordinator.prepareForBackendSwitch("ubuntu", materializeL2s = true)
        assertTrue(blocked is AppResult.Failure)
        assertEquals(ErrorCode.CONFLICT, blocked.errorOrNull()?.code)

        // 进程退出后成功放行
        prootAlive = false
        val unblocked = coordinator.prepareForBackendSwitch("ubuntu", materializeL2s = true)
        assertTrue(unblocked is AppResult.Success)

        val report = coordinator.diagnose("ubuntu")
        assertEquals(SafeModeState.ON, report.safeMode.state)
        assertEquals(1, report.hazards.size)
        assertTrue(report.recentStageCount >= 3)
        assertTrue(report.recommendations.any { it.contains("沙箱救援模式") })

        // 切入观察期并以健康启动毕业 => LKG 记录 + SafeMode OFF + running 阶段落盘
        tracker.tryExitSafeMode()
        val pinned = coordinator.recordHealthyBoot("ubuntu", upMs = RuntimeSafeModePolicy.HEALTHY_WINDOW_MS)
        assertNotNull(pinned)
        assertEquals(SafeModeState.OFF, tracker.snapshot.value.state)
        val lastStage = coordinator.evidenceStore.read(EvidenceKind.RUNTIME_STAGES).last()
        assertEquals("running", lastStage["stage"]!!.jsonPrimitive.content)
        assertEquals(0, lastStage["code"]!!.jsonPrimitive.intOrNull)
    }

    @Test
    fun `koin runtimeReliabilityModule loads and attaches evidence store to SafeModeTracker`() {
        val tracker = RuntimeSafeModeTracker(File(pathManager.metadataDir, "koin-safe-mode.json"))
        val koinApp = koinApplication {
            modules(
                module {
                    single<RuntimePathManager> { pathManager }
                    single<RuntimeSafeModeTracker> { tracker }
                    single<AppLogger> { this@RuntimeRecoveryIntegrationTest.logger }
                },
                runtimeReliabilityModule,
            )
        }
        val coordinator = koinApp.koin.get<RuntimeRecoveryCoordinator>()
        val reaper = koinApp.koin.get<ProotProcessReaper>()
        val lkg = koinApp.koin.get<RuntimeLkgSnapshotStore>()
        assertNotNull(reaper)
        assertNotNull(lkg)

        // coordinator 初始化已把 evidenceStore 挂载到 tracker
        tracker.enterSafeMode()
        assertEquals(1, coordinator.evidenceStore.read(EvidenceKind.RUNTIME_STAGES).size)
        koinApp.close()
    }

    private class TestContext(private val rootDir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = rootDir
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            nativeLibraryDir = File(rootDir, "lib").apply { mkdirs() }.absolutePath
        }
    }
}
