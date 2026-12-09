package top.wkbin.taixu.runtime.gui.ocr

import android.graphics.Bitmap

/**
 * 端侧本地文字识别统一契约（借鉴 dsh-Go `LocalOcr` / `LocalOcrBoundary`）：
 *
 * - 同步借用调用方已有截图 [Bitmap]，禁止保留引用、主动 recycle 或异步回传晚到结果；
 * - 所有 OCR 原始行与坐标均停留在本地端侧并经过边界校验，固定诊断文案绝不泄露屏幕正文；
 * - 未安装真实 OCR 引擎时显式返回 [NoLocalOcr]（[Reason.NOT_INSTALLED]），而非假装识别为空。
 */
interface GuiLocalOcr {
    val id: String
    val displayName: String
    val unavailableReason: GuiLocalOcrResult.Reason?

    fun recognize(
        bitmap: Bitmap,
        deadlineUptimeMs: Long,
        cancelled: () -> Boolean,
    ): GuiLocalOcrResult
}

sealed interface GuiLocalOcrResult {
    data class Line(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val confidence: Float? = null,
    )

    data class Recognized(val lines: List<Line>) : GuiLocalOcrResult

    data class Unavailable(val reason: Reason) : GuiLocalOcrResult

    data class Failed(val reason: Failure) : GuiLocalOcrResult

    enum class Reason {
        DISABLED,
        NOT_REQUESTED,
        NOT_INSTALLED,
        NO_FRAME,
        PRIVACY_UNVERIFIED,
        CANCELLED,
        DEADLINE,
    }

    enum class Failure {
        ENGINE,
        INVALID_RESULT,
        RESULT_LIMIT,
    }
}

/** 显式未安装后端占位，明确区分"引擎缺失"与"页面无文字"。 */
object NoLocalOcr : GuiLocalOcr {
    override val id: String = "none"
    override val displayName: String = "未安装"
    override val unavailableReason: GuiLocalOcrResult.Reason = GuiLocalOcrResult.Reason.NOT_INSTALLED

    override fun recognize(
        bitmap: Bitmap,
        deadlineUptimeMs: Long,
        cancelled: () -> Boolean,
    ): GuiLocalOcrResult = GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NOT_INSTALLED)
}

/**
 * 端侧 OCR 借帧边界守卫：
 * 严格约束开关、隐私许可、取消/超时截止时间、像素坐标合法性、置信度区间、行数与总字节上限。
 */
object GuiLocalOcrBoundary {
    const val MAX_LINES: Int = 256
    const val MAX_TEXT_BYTES: Int = 16 * 1024

    fun read(
        requested: Boolean,
        privacyAllowed: Boolean,
        width: Int,
        height: Int,
        deadlineUptimeMs: Long,
        clock: () -> Long,
        cancelled: () -> Boolean,
        recognize: () -> GuiLocalOcrResult,
    ): GuiLocalOcrResult {
        if (!requested) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NOT_REQUESTED)
        }
        if (!privacyAllowed) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.PRIVACY_UNVERIFIED)
        }
        if (width <= 0 || height <= 0) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NO_FRAME)
        }
        if (cancelled()) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.CANCELLED)
        }
        if (clock() >= deadlineUptimeMs) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DEADLINE)
        }
        val result = try {
            recognize()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.CANCELLED)
        } catch (_: Exception) {
            return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.ENGINE)
        }
        if (cancelled()) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.CANCELLED)
        }
        if (clock() >= deadlineUptimeMs) {
            return GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DEADLINE)
        }
        if (result !is GuiLocalOcrResult.Recognized) {
            return result
        }
        if (result.lines.size > MAX_LINES) {
            return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.RESULT_LIMIT)
        }
        var totalBytes = 0
        for (line in result.lines) {
            if (line.left < 0 ||
                line.top < 0 ||
                line.right <= line.left ||
                line.bottom <= line.top ||
                line.right > width ||
                line.bottom > height
            ) {
                return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.INVALID_RESULT)
            }
            val conf = line.confidence
            if (conf != null && (!conf.isFinite() || conf !in 0f..1f)) {
                return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.INVALID_RESULT)
            }
            if (line.text.length > MAX_TEXT_BYTES) {
                return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.RESULT_LIMIT)
            }
            totalBytes += line.text.toByteArray(Charsets.UTF_8).size
            if (totalBytes > MAX_TEXT_BYTES) {
                return GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.RESULT_LIMIT)
            }
        }
        return GuiLocalOcrResult.Recognized(result.lines.toList())
    }

    /** 仅返回固定诊断标签，绝不插值任何识别到的屏幕文本。 */
    fun diagnosticMessage(result: GuiLocalOcrResult): String = when (result) {
        is GuiLocalOcrResult.Recognized -> "recognized(${result.lines.size})"
        is GuiLocalOcrResult.Failed -> when (result.reason) {
            GuiLocalOcrResult.Failure.ENGINE -> "failed(engine)"
            GuiLocalOcrResult.Failure.INVALID_RESULT -> "failed(invalid_result)"
            GuiLocalOcrResult.Failure.RESULT_LIMIT -> "failed(result_limit)"
        }
        is GuiLocalOcrResult.Unavailable -> when (result.reason) {
            GuiLocalOcrResult.Reason.DISABLED -> "unavailable(disabled)"
            GuiLocalOcrResult.Reason.NOT_REQUESTED -> "unavailable(not_requested)"
            GuiLocalOcrResult.Reason.NOT_INSTALLED -> "unavailable(not_installed)"
            GuiLocalOcrResult.Reason.NO_FRAME -> "unavailable(no_frame)"
            GuiLocalOcrResult.Reason.PRIVACY_UNVERIFIED -> "unavailable(privacy_unverified)"
            GuiLocalOcrResult.Reason.CANCELLED -> "unavailable(cancelled)"
            GuiLocalOcrResult.Reason.DEADLINE -> "unavailable(deadline)"
        }
    }
}
