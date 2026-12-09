package top.wkbin.taixu.harness

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.delay
import top.wkbin.taixu.harness.plan.PhonePlan
import top.wkbin.taixu.harness.plan.PhonePlanHost
import top.wkbin.taixu.harness.plan.PhonePlanInterpreter
import top.wkbin.taixu.harness.plan.PhonePlanResult
import top.wkbin.taixu.harness.plan.PhonePlanStatus
import top.wkbin.taixu.harness.skill.PhoneSkillScriptCompiler
import top.wkbin.taixu.runtime.gui.GuiAutoDismissFinder
import top.wkbin.taixu.runtime.gui.GuiKey
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiPrimitive
import top.wkbin.taixu.runtime.gui.GuiSafetyRules
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrBoundary
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrFusion
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrRegistry
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskControl
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.runtime.virtualdisplay.VirtualScreenToolkit

/**
 * 手机操作模型端侧扩展适配器：
 * 1. 无障碍控件树稀疏时的端侧 OCR 文本节点补充融合；
 * 2. `<plan>...</plan>` 多步条件微计划执行与回执收集。
 */
internal object PhoneAgentPlanRunner {
    private const val OCR_DEADLINE_MS = 1_500L

    suspend fun enrichObservationWithOcr(
        shotBytes: ByteArray,
        observation: ScreenObservation?,
        size: Pair<Int, Int>,
        session: String,
        services: PhoneAgentServices?,
    ): ScreenObservation? {
        if (!GuiLocalOcrRegistry.isEnabled()) return observation
        if (!GuiLocalOcrFusion.shouldRunFallback(observation)) return observation
        val backend = GuiLocalOcrRegistry.activeBackend()
        if (backend.unavailableReason != null) {
            services?.log(session, "LocalOcrSkip backend=${backend.id} reason=${backend.unavailableReason}")
            return observation
        }

        var bitmap: Bitmap? = null
        return try {
            bitmap = BitmapFactory.decodeByteArray(shotBytes, 0, shotBytes.size)
            if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
                return observation
            }
            val deadline = SystemClock.elapsedRealtime() + OCR_DEADLINE_MS
            val ocrResult = GuiLocalOcrBoundary.read(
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
            val merged = GuiLocalOcrFusion.merge(
                base = observation,
                ocrResult = ocrResult,
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                displayWidth = size.first,
                displayHeight = size.second,
                fallbackPackage = observation?.packageName.orEmpty(),
            )
            services?.log(
                session,
                "LocalOcrFallback backend=${backend.id} status=${merged.ocrStatus} added=${merged.addedOcrNodes} dedup=${merged.filteredDuplicateLines}",
            )
            merged.observation ?: observation
        } finally {
            bitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    suspend fun executePlanTurn(
        session: String,
        step: Int,
        plan: PhonePlan,
        initialObservation: ScreenObservation?,
        size: Pair<Int, Int>,
        coordinator: VirtualDisplayCoordinator,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        services: PhoneAgentServices?,
        recordedSkillSteps: MutableList<PhoneSkillScriptCompiler.RecordedSkillStep>,
    ): PhonePlanResult {
        val host = VirtualDisplayPhonePlanHost(
            session = session,
            coordinator = coordinator,
            toolkit = toolkit,
            task = task,
            version = version,
            services = services,
        )
        val result = PhonePlanInterpreter(host).execute(
            plan = plan,
            initialObservation = initialObservation,
            initialSize = size,
        )
        if (result.recordedSteps.isNotEmpty()) {
            recordedSkillSteps += result.recordedSteps
        }
        services?.log(
            session,
            "PlanExec step=$step status=${result.status} completed=${result.completedSteps}/${result.totalSteps}",
        )
        return result
    }

    private class VirtualDisplayPhonePlanHost(
        private val session: String,
        private val coordinator: VirtualDisplayCoordinator,
        private val toolkit: VirtualScreenToolkit,
        private val task: PhoneTaskControl,
        private val version: Long,
        private val services: PhoneAgentServices?,
    ) : PhonePlanHost {
        override val ownPackageName: String = "top.wkbin.taixu"

        override fun isSafeToContinue(): Boolean = task.isCurrent(version)

        override suspend fun observe(): Pair<ScreenObservation?, Pair<Int, Int>?> {
            val obs = coordinator.observeDisplayTree(session, onlyInteractive = true)
            val sz = coordinator.getVideoSize(session)?.takeIf { it.first > 1 && it.second > 1 }
            return obs to sz
        }

        override suspend fun tapPixels(
            x: Int,
            y: Int,
            doubleTap: Boolean,
            longPress: Boolean,
        ): Pair<Boolean, String> {
            val primitive = when {
                doubleTap -> GuiPrimitive.DoubleTap(x, y)
                longPress -> GuiPrimitive.LongPress(x, y)
                else -> GuiPrimitive.Tap(x, y)
            }
            val res = toolkit.execute(session, primitive, ::isSafeToContinue)
            return res.success to res.message
        }

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Pair<Boolean, String> {
            val res = toolkit.execute(session, GuiPrimitive.Swipe(x1, y1, x2, y2), ::isSafeToContinue)
            return res.success to res.message
        }

        override suspend fun setText(text: String): Pair<Boolean, String> {
            val res = toolkit.setText(session, text, ::isSafeToContinue)
            return res.success to res.message
        }

        override suspend fun typeSecret(secretId: String): Pair<Boolean, String> {
            val vault = services?.secretVault ?: return false to "零明文凭据保险箱未初始化"
            val secret = vault.resolveSecret(secretId) ?: return false to "未找到凭据 ID「$secretId」"
            val res = toolkit.typeSecret(session, secret, ::isSafeToContinue)
            return res.success to res.message
        }

        override suspend fun pressKey(key: String): Pair<Boolean, String> {
            val guiKey = if (key.equals("home", ignoreCase = true)) GuiKey.HOME else GuiKey.BACK
            val res = toolkit.execute(session, GuiPrimitive.Key(guiKey), ::isSafeToContinue)
            return res.success to res.message
        }

        override suspend fun launchApp(app: String): Pair<Boolean, String> {
            val pkg = resolveLaunchablePackage(app.trim(), coordinator.installedApps())
                ?: return false to "找不到应用「$app」"
            if (!isSafeToContinue()) return false to "应用启动已中止"
            val ok = coordinator.launchApp(session, pkg)
            return ok to if (ok) "启动 $pkg" else "启动失败 $pkg"
        }

        override suspend fun dismissPopup(observation: ScreenObservation?, displayHeight: Int): GuiNode? {
            val obs = observation ?: return null
            val candidate = GuiAutoDismissFinder.findCandidate(obs, ownPackageName, displayHeight) ?: return null
            val res = toolkit.execute(session, GuiPrimitive.Tap(candidate.centerX, candidate.centerY), ::isSafeToContinue)
            return if (res.success) candidate.node else null
        }

        override suspend fun delayMs(ms: Long) {
            delay(ms)
        }

        override fun isProtectedPage(observation: ScreenObservation, displayHeight: Int): String? {
            val pkg = observation.packageName.trim()
            if (pkg.isNotEmpty() && pkg.equals(ownPackageName, ignoreCase = true)) {
                return "多步计划不可操作太墟自身界面（$pkg）"
            }
            val titles = GuiSafetyRules.extractTopTitles(observation.nodes, displayHeight)
            if (GuiSafetyRules.isProtectedPage(pkg, titles)) {
                return "触发安全围栏：多步计划禁止自动操作受保护页面（$pkg）"
            }
            return null
        }
    }

    fun formatOutcomeSummary(step: Int, thought: String?, result: PhonePlanResult): String {
        val header = thought?.takeIf { it.isNotBlank() } ?: "执行多步条件计划"
        val details = result.receipts.joinToString(" → ")
        return when (result.status) {
            PhonePlanStatus.COMPLETED -> "$step. $header（${result.completedSteps}/${result.totalSteps} 步完成）：$details"
            else -> "$step. $header（在 ${result.completedSteps}/${result.totalSteps} 步中断，${result.status}）：$details"
        }
    }

    /** 观测虚拟屏并在弹窗命中白名单时原地消解，否则按需补充端侧 OCR 文本节点。 */
    suspend fun observeOrDismissPopup(
        session: String,
        shot: ByteArray,
        size: Pair<Int, Int>,
        canAutoDismiss: Boolean,
        coordinator: VirtualDisplayCoordinator,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        services: PhoneAgentServices?,
        recordedSkillSteps: MutableList<PhoneSkillScriptCompiler.RecordedSkillStep>,
        notes: MutableList<String>,
    ): Pair<Boolean, ScreenObservation?> {
        val raw = coordinator.observeDisplayTree(session, onlyInteractive = true)
        if (canAutoDismiss) {
            val dismissed = PhoneAgentRuntimeHelper.tryAutoDismissPopup(
                session, raw, size.second, toolkit, task, version, services,
            )
            if (dismissed != null) {
                delay(350)
                val afterDismiss = coordinator.observeDisplayTree(session, onlyInteractive = true)
                recordedSkillSteps += PhoneSkillScriptCompiler.RecordedSkillStep(
                    action = PhoneAgentAction.Tap(0, 0, dismissed.id),
                    resolvedNode = dismissed,
                    before = raw,
                    after = afterDismiss,
                    localPopupDismissed = true,
                )
                notes += "自动关闭弹窗「${dismissed.text.ifBlank { dismissed.contentDesc }}」"
                return true to null
            }
        }
        return false to enrichObservationWithOcr(shot, raw, size, session, services)
    }

    /** 执行一轮 `<plan>` 多步微计划，记录轨迹并更新失败预算；返回 true 表示整体成功。 */
    suspend fun runPlanStep(
        session: String,
        step: Int,
        turn: PhoneAgentTurn,
        initialObservation: ScreenObservation?,
        size: Pair<Int, Int>,
        stateMs: Long,
        llmMs: Long,
        frame: String,
        coordinator: VirtualDisplayCoordinator,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        services: PhoneAgentServices?,
        trajectory: PhoneAgentTrajectoryRecorder.SessionRun?,
        recordedSkillSteps: MutableList<PhoneSkillScriptCompiler.RecordedSkillStep>,
        notes: MutableList<String>,
    ): Boolean {
        val plan = turn.plan ?: return false
        val planTitle = turn.thought?.takeIf { it.isNotBlank() } ?: "执行多步条件计划"
        coordinator.publishPhoneTaskProgress(planTitle, step)
        val started = System.nanoTime()
        val result = executePlanTurn(
            session, step, plan, initialObservation, size, coordinator, toolkit, task, version, services, recordedSkillSteps,
        )
        val injectMs = (System.nanoTime() - started) / 1_000_000
        trajectory?.recordStep(
            step, turn.thought, turn.addedMemory, emptyList(), result.receipts,
            initialObservation?.nodes?.size ?: 0, stateMs, llmMs, injectMs, frame,
        )
        notes += formatOutcomeSummary(step, turn.thought, result)
        return result.status == PhonePlanStatus.COMPLETED
    }
}
