package top.wkbin.taixu.runtime.gui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
data class ScreenObservation(
    val packageName: String,
    val activityName: String,
    val nodes: List<GuiNode>,
    val rawXml: String = "",
    internal val compactSummary: String? = null,
) {
    fun toAgentSummary(maxNodes: Int = 80): String =
        if (maxNodes == 80 && compactSummary != null) compactSummary else ScreenObservationDiffer.formatFullSummary(this, maxNodes)
}

class HostGuiController(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
    private val toolkit: HostGuiToolkit,
    private val hud: WorkflowGuiHudBridge,
    val safetyGate: GuiSafetyGate = GuiSafetyGate(context.packageName),
    private val confirmPrompter: GuiConfirmPrompter = GuiNotificationConfirmGate(context),
) {
    private val screenDiffer = ScreenObservationDiffer()
    /**
     * 感知屏幕状态：获取当前前台应用、Activity 及 UI 控件树
     */
    suspend fun observeScreen(onlyInteractive: Boolean = true): Result<ScreenObservation> = withContext(Dispatchers.IO) {
        hud.beginScreenOp("感知屏幕…")
        try {
            runCatching {
                // 优先走内存级无障碍节点树直读（毫秒级，免拉起 app_process）；未启用或树为空时再回退 uiautomator dump
                val fastObservation = TaiXuGuiAccessibilityService.observeDisplay(displayId = 0, onlyInteractive = onlyInteractive)
                val base = if (fastObservation != null && fastObservation.nodes.isNotEmpty()) {
                    val fg = if (fastObservation.packageName.isNotBlank() && fastObservation.activityName.isNotBlank()) {
                        fastObservation.packageName to fastObservation.activityName
                    } else {
                        val fallbackFg = getForegroundInfo()
                        fastObservation.packageName.ifBlank { fallbackFg.first } to fastObservation.activityName.ifBlank { fallbackFg.second }
                    }
                    fastObservation.copy(packageName = fg.first, activityName = fg.second)
                } else {
                    val foreground = getForegroundInfo()
                    val dumpPath = "/data/local/tmp/taixu_gui_dump.xml"
                    val fallbackDumpPath = "/sdcard/taixu_gui_dump.xml"
                    val dumpResult = privilegeManager.executeShellCommand(
                        "/system/bin/uiautomator dump $dumpPath >/dev/null 2>&1 && /system/bin/cat $dumpPath; /system/bin/rm -f $dumpPath"
                    )
                    val xmlContent = if (dumpResult.success && dumpResult.stdout.isNotBlank()) {
                        dumpResult.stdout
                    } else {
                        privilegeManager.executeShellCommand(
                            "/system/bin/uiautomator dump $fallbackDumpPath >/dev/null 2>&1 && /system/bin/cat $fallbackDumpPath; /system/bin/rm -f $fallbackDumpPath"
                        ).stdout
                    }
                    ScreenObservation(
                        packageName = foreground.first,
                        activityName = foreground.second,
                        nodes = AndroidGuiXmlParser.parse(xmlContent, onlyInteractive),
                    )
                }.also(safetyGate::recordObservation)
                base.copy(compactSummary = screenDiffer.format(base, turnEpoch = safetyGate.turnEpoch))
            }
        } finally {
            hud.endScreenOp()
        }
    }

    fun uiCoordinateRevision(): Long = UiSettleSignal.coordinateRevision()

    /**
     * 动作执行后事件驱动等待界面稳定。
     * 有 AccessibilityService 且收到过窗口事件时：在 [settleWindowMs] 内未观察到事件则立即返回；
     * 若发生界面切换则持续等到连续 [quietMs] 无新事件，上限 [maxMs]。
     * 无服务或从未收到过事件时回退固定等待 [fallbackMs]，行为与改造前一致。
     */
    suspend fun awaitUiSettled(
        settleWindowMs: Long = 350L,
        quietMs: Long = 200L,
        maxMs: Long = 1_500L,
        fallbackMs: Long = 900L,
    ) {
        if (!AccessibilityGestureBridge.isAvailable() || !UiSettleSignal.hasSignal()) {
            delay(fallbackMs)
            return
        }
        UiSettleSignal.awaitSettled(
            settleWindowMs = settleWindowMs,
            quietMs = quietMs,
            maxMs = maxMs,
        )
    }

    suspend fun execute(
        action: GuiPrimitive,
        deadline: GuiActionDeadline? = null,
    ): Result<String> {
        val verdict = safetyGate.evaluateAndConfirm(action, confirmPrompter)
        if (!verdict.allowed) {
            return Result.failure(GuiSafetyBlockedException(verdict))
        }
        hud.beginScreenOp(actionHudLabel(action))
        return try {
            runCatching {
                deadline?.markBeforeDispatch()
                val result = toolkit.execute(action, secret = safetyGate.isCurrentSecretTarget())
                if (result.success) result.toAgentLine() else error(result.toAgentLine())
            }
        } finally {
            hud.endScreenOp()
        }
    }

    private fun actionHudLabel(action: GuiPrimitive): String = when (action) {
        is GuiPrimitive.Tap -> "点击中…"
        is GuiPrimitive.DoubleTap -> "双击中…"
        is GuiPrimitive.LongPress -> "长按中…"
        is GuiPrimitive.Swipe -> "滑动中…"
        is GuiPrimitive.Scroll -> "滚动中…"
        is GuiPrimitive.Key -> "按键 ${action.key.name.lowercase()}…"
        is GuiPrimitive.PasteText -> if (safetyGate.isCurrentSecretTarget()) {
            "输入 ${GuiSafetyRules.SECRET_MASK}…"
        } else {
            "粘贴/输入中…"
        }
    }

    /** 点击屏幕坐标 (x, y) — 自动降级：无障碍手势 → cmd input → bin input */
    suspend fun click(x: Int, y: Int): Result<String> = execute(GuiPrimitive.Tap(x, y))

    suspend fun doubleClick(x: Int, y: Int): Result<String> = execute(GuiPrimitive.DoubleTap(x, y))

    suspend fun longPress(x: Int, y: Int, durationMs: Long = 800L): Result<String> =
        execute(GuiPrimitive.LongPress(x, y, durationMs))

    /** 滑动屏幕：从 (x1, y1) 滑动至 (x2, y2) */
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300): Result<String> =
        execute(GuiPrimitive.Swipe(x1, y1, x2, y2, durationMs))

    suspend fun scroll(
        direction: ScrollDirection,
        distanceRatio: Float = 0.45f,
        durationMs: Long = 350L,
    ): Result<String> = execute(GuiPrimitive.Scroll(direction, distanceRatio, durationMs))

    /**
     * 向当前焦点控件输入文本（CJK 走剪贴板粘贴，多后端降级）。
     */
    suspend fun inputText(text: String): Result<String> = execute(GuiPrimitive.PasteText(text))

    /**
     * 经凭据仓库解析后的零明文注入（`type_secret`）：明文从未经过模型，允许填入密码框并强制全链路掩码 + 清剪贴板。
     */
    suspend fun inputSecret(secretValue: String): Result<String> {
        val verdict = safetyGate.evaluateSecretVaultInjection()
        if (!verdict.allowed) return Result.failure(GuiSafetyBlockedException(verdict))
        hud.beginScreenOp("输入 ${GuiSafetyRules.SECRET_MASK}…")
        return try {
            runCatching {
                val result = toolkit.execute(GuiPrimitive.PasteText(secretValue), secret = true)
                if (result.success) "已安全填入凭据（已脱敏）" else error("填入凭据失败")
            }
        } finally {
            hud.endScreenOp()
        }
    }

    /** 发送系统导航或功能按键 */
    suspend fun sendKey(keyName: String): Result<String> {
        val key = GuiKey.parse(keyName)
            ?: return Result.failure(IllegalArgumentException("未知按键：$keyName（支持 back/home/recents/enter/delete/paste/power）"))
        return execute(GuiPrimitive.Key(key))
    }

    /**
     * 启动指定 Android 应用
     */
    suspend fun launchApp(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val verdict = safetyGate.evaluateTargetPackage(packageName)
            if (verdict.blocked) throw GuiSafetyBlockedException(verdict)
            val pm = context.packageManager
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                "已启动应用：$packageName"
            } else {
                // 回退 monkey 唤醒
                val res = privilegeManager.executeShellCommand(
                    "/system/bin/monkey -p ${ShellQuote.of(packageName)} -c android.intent.category.LAUNCHER 1"
                )
                if (res.success) "已通过 shell 唤起应用：$packageName" else error("无法启动应用 $packageName：${res.stderr}")
            }
        }
    }

    /** 截取当前屏幕并保存至指定路径（截图期间隐藏 HUD 浮窗） */
    suspend fun captureScreenshot(targetPath: String): Result<String> = withContext(Dispatchers.IO) {
        hud.beginScreenOp("截屏中…")
        try {
            captureHostScreenshot(targetPath) { privilegeManager.executeShellCommand(it) }
        } finally {
            hud.endScreenOp()
        }
    }

    /** 通过 Context 发送广播；失败时由调用方决定是否回退特权 am broadcast。 */
    fun sendBroadcastIntent(
        action: String,
        packageName: String? = null,
        component: String? = null,
        extras: Map<String, String> = emptyMap(),
    ): Result<String> = runCatching {
        val intent = Intent(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        packageName?.takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
        component?.takeIf { it.isNotBlank() }?.let { intent.component = parseComponent(it) }
        putExtras(intent, extras)
        context.sendBroadcast(intent)
        "已发送广播：$action" + (packageName?.let { " → $it" } ?: "")
    }

    fun startActivityIntent(
        component: String? = null,
        action: String? = null,
        dataUri: String? = null,
        mimeType: String? = null,
        extras: Map<String, String> = emptyMap(),
    ): Result<String> = runCatching {
        require(!component.isNullOrBlank() || !action.isNullOrBlank() || !dataUri.isNullOrBlank()) {
            "start_activity 至少需要 component、action 或 dataUri 之一"
        }
        val intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        component?.takeIf { it.isNotBlank() }?.let { intent.component = parseComponent(it) }
        action?.takeIf { it.isNotBlank() }?.let { intent.action = it }
        dataUri?.takeIf { it.isNotBlank() }?.let { uri ->
            if (mimeType.isNullOrBlank()) intent.data = Uri.parse(uri) else intent.setDataAndType(Uri.parse(uri), mimeType)
        }
        putExtras(intent, extras)
        context.startActivity(intent)
        "已启动 Activity：" + listOfNotNull(component, action, dataUri).joinToString(" ")
    }

    suspend fun forceStopApp(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = privilegeManager.executeShellCommand("/system/bin/am force-stop ${ShellQuote.of(packageName)}")
            if (res.success) "已强制停止：$packageName" else error(res.stderr.ifBlank { "force-stop 失败" })
        }
    }

    suspend fun clearAppData(packageName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val res = privilegeManager.executeShellCommand("/system/bin/pm clear ${ShellQuote.of(packageName)}")
            if (res.success) "已清除数据：$packageName\n${res.stdout}".trim() else error(res.stderr.ifBlank { "pm clear 失败" })
        }
    }

    suspend fun waitForForeground(packageName: String, timeoutMs: Long = 15_000L): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val deadlineMs = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(500L)
            val deadline = GuiActionDeadline(deadlineMs)
            while (deadline.permits()) {
                val (pkg, activity) = getForegroundInfo()
                if (pkg.equals(packageName, ignoreCase = true)) return@runCatching "前台已就绪：$pkg/$activity"
                val slice = (deadlineMs - SystemClock.elapsedRealtime()).coerceIn(1L, 400L)
                if (AccessibilityGestureBridge.isAvailable() && UiSettleSignal.hasSignal()) UiSettleSignal.awaitNextChange(slice)
                else delay(slice)
            }
            val (pkg, activity) = getForegroundInfo()
            error("等待前台超时：期望 $packageName，当前 $pkg/$activity")
        }
    }

    fun showToast(text: String): Result<String> = runCatching {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
        "已弹出 Toast：$text"
    }

    @Suppress("DEPRECATION")
    fun vibrate(durationMs: Long = 200L): Result<String> = runCatching {
        val ms = durationMs.coerceIn(10L, 5_000L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(VibratorManager::class.java)
            manager.defaultVibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(ms)
            }
        }
        "已震动 ${ms}ms"
    }

    fun clipboardSet(text: String): Result<String> = runCatching {
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        Handler(Looper.getMainLooper()).post {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("taixu-workflow", text))
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(3, TimeUnit.SECONDS)) {
            error("写入剪贴板超时")
        }
        error?.let { throw it }
        "已写入剪贴板（${text.length} 字符）"
    }

    fun clipboardGet(): Result<String> = runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        text
    }

    suspend fun foregroundPackage(): Pair<String, String> = getForegroundInfo()

    private fun putExtras(intent: Intent, extras: Map<String, String>) {
        extras.forEach { (rawKey, rawValue) ->
            val (key, type) = parseExtraKey(rawKey)
            when (type) {
                "int" -> intent.putExtra(key, rawValue.toInt())
                "long" -> intent.putExtra(key, rawValue.toLong())
                "bool", "boolean" -> intent.putExtra(key, rawValue.toBooleanStrictOrNull() ?: rawValue.equals("1"))
                "float" -> intent.putExtra(key, rawValue.toFloat())
                "uri" -> intent.putExtra(key, Uri.parse(rawValue))
                else -> intent.putExtra(key, rawValue)
            }
        }
    }

    private fun parseExtraKey(raw: String): Pair<String, String> {
        val parts = raw.split(':', limit = 2)
        return if (parts.size == 2 && parts[1] in setOf("int", "long", "bool", "boolean", "float", "uri", "string")) {
            parts[0] to parts[1]
        } else if (parts.size == 2 && parts[0] in setOf("int", "long", "bool", "boolean", "float", "uri", "string")) {
            parts[1] to parts[0]
        } else {
            raw to "string"
        }
    }

    private fun parseComponent(value: String): ComponentName {
        ComponentName.unflattenFromString(value)?.let { return it }
        if (value.contains('/')) {
            val pkg = value.substringBefore('/')
            val cls = value.substringAfter('/')
            val fullClass = if (cls.startsWith('.')) "$pkg$cls" else cls
            return ComponentName(pkg, fullClass)
        }
        error("无法解析组件：$value")
    }

    private suspend fun getForegroundInfo(): Pair<String, String> {
        val res = privilegeManager.executeShellCommand(
            "/system/bin/dumpsys activity activities | /system/bin/grep -E 'topResumedActivity|mResumedActivity' | /system/bin/head -n 1"
        )
        if (!res.success || res.stdout.isBlank()) return "Unknown" to "Unknown"
        // 匹配格式形如：topResumedActivity=ActivityRecord{... u0 com.tencent.mm/.ui.LauncherUI ...}
        val match = Regex("([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.]+)").find(res.stdout)
        return if (match != null) {
            val (pkg, act) = match.destructured
            pkg to act
        } else {
            "Unknown" to "Unknown"
        }
    }
}
