package top.wkbin.taixu.runtime.gui.selfcheck

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.runtime.gui.AccessibilityGestureBridge
import top.wkbin.taixu.runtime.gui.GuiAccessibilityEnabler
import top.wkbin.taixu.runtime.gui.GuiPrimitive
import top.wkbin.taixu.runtime.gui.HostGuiController
import top.wkbin.taixu.runtime.gui.HostGuiToolkit
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.gui.captureHostScreenshot
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrBoundary
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrRegistry
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrResult
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.runtime.virtualdisplay.VirtualScreenToolkit

/**
 * 真机自检驱动装配与主屏 / 分身虚拟屏物理驱动实现。
 */
object PhoneSelfCheckDrivers {
    fun createRunner(
        context: Context,
        privilegeManager: PrivilegeManager,
        accessibilityEnabler: GuiAccessibilityEnabler,
        hostGuiController: HostGuiController,
        hostGuiToolkit: HostGuiToolkit,
        virtualDisplayCoordinator: VirtualDisplayCoordinator,
        virtualScreenToolkit: VirtualScreenToolkit,
    ): PhoneSelfCheckRunner {
        GuiLocalOcrRegistry.initialize(context)
        return PhoneSelfCheckRunner(
            mainDriverFactory = {
                MainScreenSelfCheckDriver(
                    context = context.applicationContext,
                    privilegeManager = privilegeManager,
                    accessibilityEnabler = accessibilityEnabler,
                    guiController = hostGuiController,
                    toolkit = hostGuiToolkit,
                )
            },
            virtualDriverFactory = {
                VirtualDisplaySelfCheckDriver(
                    context = context.applicationContext,
                    privilegeManager = privilegeManager,
                    coordinator = virtualDisplayCoordinator,
                    toolkit = virtualScreenToolkit,
                )
            },
        )
    }

    internal suspend fun runLocalOcrOnPng(pngBytes: ByteArray): GuiLocalOcrResult = withContext(Dispatchers.Default) {
        if (!GuiLocalOcrRegistry.isEnabled()) {
            return@withContext GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DISABLED)
        }
        val backend = GuiLocalOcrRegistry.activeBackend()
        if (backend.unavailableReason != null) {
            return@withContext GuiLocalOcrResult.Unavailable(backend.unavailableReason!!)
        }
        var bitmap: Bitmap? = null
        try {
            bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
                return@withContext GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NO_FRAME)
            }
            val deadline = SystemClock.elapsedRealtime() + 1_500L
            GuiLocalOcrBoundary.read(
                requested = true,
                privacyAllowed = true,
                width = bitmap.width,
                height = bitmap.height,
                deadlineUptimeMs = deadline,
                clock = SystemClock::elapsedRealtime,
                cancelled = { false },
            ) {
                backend.recognize(bitmap, deadline) { false }
            }
        } finally {
            bitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
        }
    }
}

private class MainScreenSelfCheckDriver(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
    private val accessibilityEnabler: GuiAccessibilityEnabler,
    private val guiController: HostGuiController,
    private val toolkit: HostGuiToolkit,
) : PhoneSelfCheckDriver {
    override val mode: PhoneSelfCheckMode = PhoneSelfCheckMode.MAIN_SCREEN

    override suspend fun checkPrerequisites(): Pair<StageStatus, String> {
        accessibilityEnabler.ensureEnabled()
        val a11yReady = AccessibilityGestureBridge.isAvailable()
        val priv = privilegeManager.state.value
        val shellReady = priv.shizukuAvailable || priv.rootAvailable
        return when {
            a11yReady && shellReady -> StageStatus.PASS to "无障碍服务与特权 Shell 均已就绪"
            a11yReady -> StageStatus.WARN to "无障碍已启用（特权 Shell 未激活，若主屏截屏失败请开启 Shizuku/Root）"
            shellReady -> StageStatus.WARN to "特权 Shell 已就绪，无障碍服务未连接（将尝试 uiautomator / input 降级通路）"
            else -> StageStatus.FAIL to "无障碍服务与 Shizuku/Root 均未启用，无法操控主屏"
        }
    }

    override suspend fun launchTarget(runId: String, fullMode: Boolean): Result<String> = withContext(Dispatchers.Main) {
        runCatching {
            val intent = Intent(context, PhoneSelfCheckTargetActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(PhoneSelfCheckContract.EXTRA_RUN_ID, runId)
                putExtra(PhoneSelfCheckContract.EXTRA_FULL_MODE, fullMode)
            }
            context.startActivity(intent)
            "主屏靶场启动指令已发出"
        }
    }

    override suspend fun captureScreenshotPng(): Result<ByteArray> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "selfcheck").apply { mkdirs() }
        val file = File(dir, "main-${UUID.randomUUID()}.png")
        try {
            val res = captureHostScreenshot(file.absolutePath) { cmd -> privilegeManager.executeShellCommand(cmd) }
            if (res.isFailure) return@withContext Result.failure(res.exceptionOrNull() ?: IllegalStateException("主屏截屏失败"))
            Result.success(file.readBytes())
        } finally {
            file.delete()
        }
    }

    override suspend fun observeTree(): Result<ScreenObservation> =
        guiController.observeScreen(onlyInteractive = false)

    override suspend fun tap(x: Int, y: Int): Result<String> {
        val res = toolkit.execute(GuiPrimitive.Tap(x, y))
        return if (res.success) Result.success(res.message) else Result.failure(IllegalStateException(res.message))
    }

    override suspend fun setText(text: String): Result<String> {
        val res = toolkit.execute(GuiPrimitive.PasteText(text))
        return if (res.success) Result.success(res.message) else Result.failure(IllegalStateException(res.message))
    }

    override suspend fun runLocalOcr(pngBytes: ByteArray): GuiLocalOcrResult =
        PhoneSelfCheckDrivers.runLocalOcrOnPng(pngBytes)

    override suspend fun cleanup() {
        File(context.cacheDir, "selfcheck").deleteRecursively()
    }
}

private class VirtualDisplaySelfCheckDriver(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
    private val coordinator: VirtualDisplayCoordinator,
    private val toolkit: VirtualScreenToolkit,
) : PhoneSelfCheckDriver {
    override val mode: PhoneSelfCheckMode = PhoneSelfCheckMode.VIRTUAL_DISPLAY
    private var createdSession = false

    override suspend fun checkPrerequisites(): Pair<StageStatus, String> {
        val displayId = coordinator.getDisplayId(SELFCHECK_SESSION_ID)
            ?: coordinator.ensureVirtualDisplay(SELFCHECK_SESSION_ID)
        return if (displayId != null) {
            createdSession = true
            StageStatus.PASS to "分身虚拟屏已就绪（displayId=$displayId）"
        } else {
            val detail = coordinator.creationFailure(SELFCHECK_SESSION_ID).ifBlank {
                "请先开启虚拟屏开关并确认 Shizuku/Root 可用"
            }
            StageStatus.FAIL to detail
        }
    }

    override suspend fun launchTarget(runId: String, fullMode: Boolean): Result<String> {
        val displayId = coordinator.getDisplayId(SELFCHECK_SESSION_ID)
            ?: return Result.failure(IllegalStateException("分身虚拟屏会话未创建"))
        val component = "${context.packageName}/${PhoneSelfCheckContract.TARGET_ACTIVITY_CLASS}"
        val cmd = buildString {
            append("am start --display ").append(displayId)
            append(" -n ").append(ShellQuote.of(component))
            append(" --es ").append(ShellQuote.of(PhoneSelfCheckContract.EXTRA_RUN_ID))
            append(' ').append(ShellQuote.of(runId))
            append(" --ez ").append(ShellQuote.of(PhoneSelfCheckContract.EXTRA_FULL_MODE))
            append(' ').append(fullMode)
        }
        val shellRes = privilegeManager.executeShellCommand(cmd)
        if (shellRes.success) return Result.success("已在虚拟屏 display=$displayId 启动靶场")

        return withContext(Dispatchers.Main) {
            runCatching {
                val intent = Intent(context, PhoneSelfCheckTargetActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    putExtra(PhoneSelfCheckContract.EXTRA_RUN_ID, runId)
                    putExtra(PhoneSelfCheckContract.EXTRA_FULL_MODE, fullMode)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val opts = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
                    context.startActivity(intent, opts)
                } else {
                    context.startActivity(intent)
                }
                "已在虚拟屏 display=$displayId 回退启动靶场"
            }
        }
    }

    override suspend fun captureScreenshotPng(): Result<ByteArray> {
        val bytes = coordinator.requestScreenshot(SELFCHECK_SESSION_ID)
            ?: return Result.failure(IllegalStateException("虚拟屏截图返回为空"))
        return Result.success(bytes)
    }

    override suspend fun observeTree(): Result<ScreenObservation> {
        val obs = coordinator.observeDisplayTree(SELFCHECK_SESSION_ID, onlyInteractive = false)
            ?: return Result.failure(IllegalStateException("虚拟屏未能读取到控件树"))
        return Result.success(obs)
    }

    override suspend fun tap(x: Int, y: Int): Result<String> {
        val res = toolkit.execute(SELFCHECK_SESSION_ID, GuiPrimitive.Tap(x, y))
        return if (res.success) Result.success(res.message) else Result.failure(IllegalStateException(res.message))
    }

    override suspend fun setText(text: String): Result<String> {
        val res = toolkit.setText(SELFCHECK_SESSION_ID, text)
        return if (res.success) Result.success(res.message) else Result.failure(IllegalStateException(res.message))
    }

    override suspend fun runLocalOcr(pngBytes: ByteArray): GuiLocalOcrResult =
        PhoneSelfCheckDrivers.runLocalOcrOnPng(pngBytes)

    override suspend fun cleanup() {
        if (createdSession) {
            runCatching { coordinator.closeSession(SELFCHECK_SESSION_ID) }
            createdSession = false
        }
    }

    companion object {
        private const val SELFCHECK_SESSION_ID = "__taixu_selfcheck__"
    }
}
