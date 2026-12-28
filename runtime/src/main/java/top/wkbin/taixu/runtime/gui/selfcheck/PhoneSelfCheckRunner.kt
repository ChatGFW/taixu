package top.wkbin.taixu.runtime.gui.selfcheck

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrBoundary
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrResult

/**
 * 单次真机操控链路自检物理驱动边界（支持主屏/分身虚拟屏与 JVM 假驱动单测）。
 */
interface PhoneSelfCheckDriver {
    val mode: PhoneSelfCheckMode
    suspend fun checkPrerequisites(): Pair<StageStatus, String>
    suspend fun launchTarget(runId: String, fullMode: Boolean): Result<String>
    suspend fun captureScreenshotPng(): Result<ByteArray>
    suspend fun observeTree(): Result<ScreenObservation>
    suspend fun tap(x: Int, y: Int): Result<String>
    suspend fun setText(text: String): Result<String>
    suspend fun runLocalOcr(pngBytes: ByteArray): GuiLocalOcrResult
    suspend fun cleanup()
}

internal object ScreenshotFrameValidator {
    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val RIFF_SIG = byteArrayOf(0x52, 0x49, 0x46, 0x46)
    private val WEBP_SIG = byteArrayOf(0x57, 0x45, 0x42, 0x50)

    fun detectImageFormat(bytes: ByteArray): String? {
        if (bytes.size < 32) return null
        if (PNG_SIG.indices.all { i -> bytes[i] == PNG_SIG[i] }) return "PNG"
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "JPEG"
        if (RIFF_SIG.indices.all { i -> bytes[i] == RIFF_SIG[i] } &&
            WEBP_SIG.indices.all { i -> bytes[8 + i] == WEBP_SIG[i] }
        ) {
            return "WebP"
        }
        return null
    }

    fun hasValidPngHeader(bytes: ByteArray): Boolean = detectImageFormat(bytes) == "PNG"

    fun hasValidImageHeader(bytes: ByteArray): Boolean = detectImageFormat(bytes) != null

    /**
     * 校验 PNG/JPEG/WebP 字节非空；在真实 Android 环境下进一步抽样核验非纯黑/全透明帧。
     */
    fun validate(bytes: ByteArray): Pair<Boolean, String> {
        val format = detectImageFormat(bytes)
        if (format == null) {
            val headHint = if (bytes.isEmpty()) {
                ""
            } else {
                val hex = bytes.take(4).joinToString("") { "%02X".format(it) }
                ", head=$hex"
            }
            return false to "截图为空或非有效图片数据（${bytes.size} bytes$headHint）"
        }
        val bmp: Bitmap? = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        if (bmp == null) {
            return true to "$format 头校验通过（${bytes.size} bytes）"
        }
        return try {
            if (bmp.width <= 0 || bmp.height <= 0) return false to "截图宽高异常"
            var nonBlackSamples = 0
            for (sy in 1..4) {
                for (sx in 1..4) {
                    val px = bmp.getPixel((bmp.width * sx / 5).coerceIn(0, bmp.width - 1), (bmp.height * sy / 5).coerceIn(0, bmp.height - 1))
                    if (Color.alpha(px) > 0 && (Color.red(px) > 12 || Color.green(px) > 12 || Color.blue(px) > 12)) {
                        nonBlackSamples++
                    }
                }
            }
            if (nonBlackSamples == 0) {
                false to "检测到纯黑帧（${bmp.width}x${bmp.height}）"
            } else {
                true to "截图正常（$format ${bmp.width}x${bmp.height}，${bytes.size / 1024} KB）"
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}

/**
 * 一键手机操控全链路自检协调器：
 * 通过临时本地靶场依次检验 前置状态 → 拉起窗口 → 截屏非黑帧 → 读树 → OCR → 点击计数 → 中英文输入，
 * 无论成功、失败还是取消都在 `finally` 中释放靶场与驱动会话。
 */
class PhoneSelfCheckRunner(
    private val mainDriverFactory: () -> PhoneSelfCheckDriver,
    private val virtualDriverFactory: () -> PhoneSelfCheckDriver,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
) {
    private val running = AtomicBoolean(false)

    suspend fun run(
        mode: PhoneSelfCheckMode,
        profile: PhoneSelfCheckProfile = PhoneSelfCheckProfile.FULL,
    ): PhoneSelfCheckReport {
        val runId = UUID.randomUUID().toString()
        if (!running.compareAndSet(false, true)) {
            return PhoneSelfCheckReport(
                runId = runId,
                mode = mode,
                profile = profile,
                overallPassed = false,
                totalDurationMs = 0L,
                items = listOf(PhoneSelfCheckItem(PhoneSelfCheckStage.PRIVILEGE_AND_SERVICE, StageStatus.FAIL, "已有自检任务正在运行，请稍候")),
                summary = "自检互斥锁命中：请等待当前自检完成",
            )
        }

        val startAt = clockMs()
        val items = ArrayList<PhoneSelfCheckItem>(9)
        val driver = when (mode) {
            PhoneSelfCheckMode.MAIN_SCREEN -> mainDriverFactory()
            PhoneSelfCheckMode.VIRTUAL_DISPLAY -> virtualDriverFactory()
        }
        val ticket = PhoneSelfCheckTargetRegistry.openTicket(runId, fullMode = profile == PhoneSelfCheckProfile.FULL)
        var coreFailed = false

        try {
            val (prereqStatus, prereqMsg) = timed(items, PhoneSelfCheckStage.PRIVILEGE_AND_SERVICE) {
                driver.checkPrerequisites()
            }
            if (prereqStatus == StageStatus.FAIL) {
                coreFailed = true
                return buildReport(runId, mode, profile, startAt, items, "前置条件未就绪：$prereqMsg")
            }

            val launchOk = timedStep(items, PhoneSelfCheckStage.TARGET_LAUNCH) {
                val res = driver.launchTarget(runId, profile == PhoneSelfCheckProfile.FULL)
                if (res.isFailure) return@timedStep StageStatus.FAIL to (res.exceptionOrNull()?.message ?: "启动靶场失败")
                val attached = pollUntil(3_500L) { ticket.attachedDisplayId >= 0 }
                if (attached) StageStatus.PASS to "靶场就绪（display=${ticket.attachedDisplayId}）"
                else StageStatus.FAIL to "靶场窗口未在超时内完成挂载"
            }
            if (!launchOk) {
                coreFailed = true
                return buildReport(runId, mode, profile, startAt, items, "靶场窗口拉起失败")
            }

            var capturedPng: ByteArray? = null
            val shotOk = timedStep(items, PhoneSelfCheckStage.SCREENSHOT_CAPTURE) {
                val res = driver.captureScreenshotPng()
                var bytes = res.getOrNull()
                    ?: return@timedStep StageStatus.FAIL to (res.exceptionOrNull()?.message ?: "截屏失败")
                var (valid, msg) = ScreenshotFrameValidator.validate(bytes)
                if (!valid && msg.startsWith("检测到纯黑帧")) {
                    sleepMs(250L)
                    driver.captureScreenshotPng().getOrNull()?.let { retryBytes ->
                        bytes = retryBytes
                        val retryResult = ScreenshotFrameValidator.validate(retryBytes)
                        valid = retryResult.first
                        msg = retryResult.second
                    }
                }
                capturedPng = bytes
                (if (valid) StageStatus.PASS else StageStatus.FAIL) to msg
            }
            if (!shotOk) coreFailed = true

            var buttonNode: GuiNode? = null
            var editNode: GuiNode? = null
            val marker = PhoneSelfCheckContract.markerToken(runId)
            val treeOk = timedStep(items, PhoneSelfCheckStage.UI_TREE_READ) {
                var lastObs: ScreenObservation? = null
                val found = pollUntil(2_500L) {
                    val obs = driver.observeTree().getOrNull() ?: return@pollUntil false
                    lastObs = obs
                    findMarker(obs, marker) != null && findByIdSuffix(obs, PhoneSelfCheckContract.BUTTON_ID_NAME) != null
                }
                val obs = lastObs
                if (!found || obs == null) {
                    return@timedStep StageStatus.FAIL to "未读到靶场标识或按钮节点（请检查无障碍服务或宿主进程状态）"
                }
                buttonNode = findByIdSuffix(obs, PhoneSelfCheckContract.BUTTON_ID_NAME)
                editNode = findByIdSuffix(obs, PhoneSelfCheckContract.EDIT_ID_NAME)
                val counterText = findByIdSuffix(obs, PhoneSelfCheckContract.COUNTER_ID_NAME)?.text?.trim().orEmpty()
                StageStatus.PASS to "识别到 ${obs.nodes.size} 个控件，计数器初值=$counterText"
            }
            if (!treeOk) coreFailed = true

            capturedPng?.let { png ->
                timedStep(items, PhoneSelfCheckStage.LOCAL_OCR_PROBE) {
                    val res = driver.runLocalOcr(png)
                    when (res) {
                        is GuiLocalOcrResult.Recognized -> StageStatus.PASS to "识别出 ${res.lines.size} 行文本（${GuiLocalOcrBoundary.diagnosticMessage(res)}）"
                        is GuiLocalOcrResult.Unavailable -> StageStatus.SKIPPED to "未运行端侧 OCR：${GuiLocalOcrBoundary.diagnosticMessage(res)}"
                        is GuiLocalOcrResult.Failed -> StageStatus.WARN to "端侧 OCR 异常：${GuiLocalOcrBoundary.diagnosticMessage(res)}"
                    }
                }
            }

            buttonNode?.let { btn ->
                val tapOk = timedStep(items, PhoneSelfCheckStage.TAP_INJECTION) {
                    val before = ticket.tapCount
                    val res = driver.tap(btn.centerX, btn.centerY)
                    if (res.isFailure) return@timedStep StageStatus.FAIL to (res.exceptionOrNull()?.message ?: "点击注入失败")
                    val counted = pollUntil(2_000L) { ticket.tapCount > before }
                    if (!counted) return@timedStep StageStatus.FAIL to "点击未送达靶场按钮"
                    val reflected = pollUntil(1_500L) {
                        val obs = driver.observeTree().getOrNull() ?: return@pollUntil false
                        findByIdSuffix(obs, PhoneSelfCheckContract.COUNTER_ID_NAME)?.text?.trim() == ticket.tapCount.toString()
                    }
                    if (reflected) StageStatus.PASS to "点击成功（计数 ${before} → ${ticket.tapCount} 且控件树回读一致）"
                    else StageStatus.WARN to "点击计数增至 ${ticket.tapCount}，但控件树文本刷新延迟"
                }
                if (!tapOk) coreFailed = true
            }

            if (profile == PhoneSelfCheckProfile.FULL && editNode != null) {
                val edit = editNode!!
                val asciiOk = verifyTextInput(items, PhoneSelfCheckStage.TEXT_INPUT_ASCII, PhoneSelfCheckContract.ASCII_TEXT, edit, ticket, driver)
                if (!asciiOk) coreFailed = true
                val zhOk = verifyTextInput(items, PhoneSelfCheckStage.TEXT_INPUT_ZH, PhoneSelfCheckContract.ZH_TEXT, edit, ticket, driver)
                if (!zhOk) coreFailed = true
            } else if (profile == PhoneSelfCheckProfile.FULL) {
                items += PhoneSelfCheckItem(PhoneSelfCheckStage.TEXT_INPUT_ASCII, StageStatus.SKIPPED, "前置未读到输入框节点，跳过输入校验")
            }

            val summary = if (!coreFailed) "核心控制链路全线畅通（截屏 / 控件树 / 物理点击 / 中英文输入正常）" else "发现链路异常，请查看下方失败项定位原因"
            return buildReport(runId, mode, profile, startAt, items, summary, overallOverride = !coreFailed)
        } finally {
            withContext(NonCancellable) {
                val cleanupStart = clockMs()
                val err = runCatching {
                    ticket.close()
                    driver.cleanup()
                }.exceptionOrNull()
                items += PhoneSelfCheckItem(
                    stage = PhoneSelfCheckStage.CLEANUP,
                    status = if (err == null) StageStatus.PASS else StageStatus.WARN,
                    detail = if (err == null) "已关闭自检靶场并回收临时会话" else "清理异常：${err.message}",
                    durationMs = (clockMs() - cleanupStart).coerceAtLeast(0L),
                )
                running.set(false)
            }
        }
    }

    private suspend fun verifyTextInput(
        items: MutableList<PhoneSelfCheckItem>,
        stage: PhoneSelfCheckStage,
        expectedText: String,
        editNode: GuiNode,
        ticket: PhoneSelfCheckTargetRegistry.Ticket,
        driver: PhoneSelfCheckDriver,
    ): Boolean = timedStep(items, stage) {
        val tapRes = driver.tap(editNode.centerX, editNode.centerY)
        if (tapRes.isFailure) return@timedStep StageStatus.FAIL to "聚焦输入框失败"
        sleepMs(180L)
        val setRes = driver.setText(expectedText)
        if (setRes.isFailure) return@timedStep StageStatus.FAIL to (setRes.exceptionOrNull()?.message ?: "输入文本失败")
        val delivered = pollUntil(2_000L) { ticket.currentInputText.contains(expectedText) }
        if (!delivered) {
            return@timedStep StageStatus.FAIL to "靶场未收到完整文本（实际=${ticket.currentInputText.take(24)}）"
        }
        val readback = pollUntil(1_500L) {
            val obs = driver.observeTree().getOrNull() ?: return@pollUntil false
            findByIdSuffix(obs, PhoneSelfCheckContract.EDIT_ID_NAME)?.text?.contains(expectedText) == true
        }
        if (readback) StageStatus.PASS to "输入并回读一致（${expectedText.length} 字）"
        else StageStatus.WARN to "靶场已收到输入，但控件树回读延迟"
    }

    private suspend fun pollUntil(timeoutMs: Long, predicate: suspend () -> Boolean): Boolean {
        val deadline = clockMs() + timeoutMs
        while (true) {
            if (predicate()) return true
            if (clockMs() >= deadline) return false
            sleepMs(140L)
        }
    }

    private suspend fun timed(
        items: MutableList<PhoneSelfCheckItem>,
        stage: PhoneSelfCheckStage,
        block: suspend () -> Pair<StageStatus, String>,
    ): Pair<StageStatus, String> {
        val s = clockMs()
        val res = runCatching { block() }.getOrElse { StageStatus.FAIL to (it.message ?: it::class.java.simpleName) }
        items += PhoneSelfCheckItem(stage, res.first, res.second, (clockMs() - s).coerceAtLeast(0L))
        return res
    }

    private suspend fun timedStep(
        items: MutableList<PhoneSelfCheckItem>,
        stage: PhoneSelfCheckStage,
        block: suspend () -> Pair<StageStatus, String>,
    ): Boolean = timed(items, stage, block).first != StageStatus.FAIL

    private fun buildReport(
        runId: String,
        mode: PhoneSelfCheckMode,
        profile: PhoneSelfCheckProfile,
        startAt: Long,
        items: List<PhoneSelfCheckItem>,
        summary: String,
        overallOverride: Boolean? = null,
    ): PhoneSelfCheckReport = PhoneSelfCheckReport(
        runId = runId,
        mode = mode,
        profile = profile,
        overallPassed = overallOverride ?: items.none { it.status == StageStatus.FAIL },
        totalDurationMs = (clockMs() - startAt).coerceAtLeast(0L),
        items = items.toList(),
        summary = summary,
    )

    private fun findMarker(obs: ScreenObservation, marker: String): GuiNode? =
        obs.nodes.firstOrNull {
            it.contentDescriptionMatches(marker) ||
                it.resourceId.endsWith("/${PhoneSelfCheckContract.MARKER_ID_NAME}")
        }

    private fun findByIdSuffix(obs: ScreenObservation, idName: String): GuiNode? =
        obs.nodes.firstOrNull { it.resourceId.endsWith("/$idName") }

    private fun GuiNode.contentDescriptionMatches(expected: String): Boolean =
        contentDesc.trim() == expected || text.trim() == expected
}
