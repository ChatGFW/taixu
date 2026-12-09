package top.wkbin.taixu.runtime.gui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.annotation.TargetApi
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Android 13+ 无障碍 `InputMethod` 单次聚焦连接封装与回调观察器（净室移植自 dsh-Go `FocusInputMethod33` / `FocusCapturedInput33`）。
 *
 * - 严格约束回调在主 Looper、IPC 读写与单次 `commitOnce` 在工作线程执行；
 * - [FocusCapturedInput33] 强制单次提交（`AtomicBoolean`）且在调度前后校验编辑框代次未漂移。
 */
@TargetApi(33)
internal class FocusInputMethod33(
    private val service: AccessibilityService,
    private val observation: FocusInputObservation,
) : InputMethod(service) {
    private var token = observation.replaceAdapter()

    fun reconnect() {
        check(Looper.myLooper() == Looper.getMainLooper())
        token = observation.replaceAdapter()
    }

    fun capture(): FocusCapturedInput33? {
        check(Looper.myLooper() == Looper.getMainLooper())
        val snapshot = observation.snapshot() ?: return null
        if (!observation.isEditorCurrent(token, snapshot)) return null
        val connection = currentInputConnection ?: return null
        return FocusCapturedInput33(connection, observation, token, snapshot)
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        val window = runCatching {
            val focused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@runCatching null
            val pkg = attribute.packageName ?: return@runCatching null
            val resName = service.packageManager.getResourcesForApplication(pkg).getResourceName(attribute.fieldId)
            focused.takeIf {
                it.isFocused && it.isEditable &&
                    it.packageName?.toString() == pkg &&
                    it.viewIdResourceName == resName
            }?.windowId?.takeIf { it >= 0 }
        }.getOrNull()

        observation.start(
            token = token,
            editor = FocusInputObservation.Editor(
                packageName = attribute.packageName,
                fieldId = attribute.fieldId,
                inputType = attribute.inputType,
                imeOptions = attribute.imeOptions,
                windowId = window,
            ),
            start = attribute.initialSelStart,
            end = attribute.initialSelEnd,
        )
    }

    override fun onFinishInput() {
        observation.finish(token)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        observation.selection(token, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }
}

@TargetApi(33)
internal class FocusCapturedInput33 internal constructor(
    private val connection: InputMethod.AccessibilityInputConnection,
    private val observation: FocusInputObservation,
    private val adapter: Any,
    val snapshot: FocusInputObservation.Snapshot,
) {
    private val dispatched = AtomicBoolean(false)
    val attempted: Boolean get() = dispatched.get()

    fun currentBeforeDispatch(): Boolean = !attempted && observation.isCurrent(snapshot)

    fun sameEditor(): Boolean = observation.isEditorCurrent(adapter, snapshot)

    fun readBounded(deadlineUptimeMs: Long): FocusReadback.Sample? {
        check(Looper.myLooper() != Looper.getMainLooper())
        val afterAttempt = attempted
        fun stillValid() = if (afterAttempt) sameEditor() else currentBeforeDispatch()
        if (Thread.currentThread().isInterrupted || SystemClock.uptimeMillis() >= deadlineUptimeMs || !stillValid()) {
            return null
        }
        val knownSelection = observation.snapshot() ?: return null
        if (knownSelection.selectionStart >= 0 && knownSelection.selectionEnd >= 0 &&
            abs(knownSelection.selectionEnd.toLong() - knownSelection.selectionStart) > 4096L
        ) {
            return null
        }
        val result = connection.getSurroundingText(1024, 1024, 0) ?: return null
        if (Thread.currentThread().isInterrupted || SystemClock.uptimeMillis() >= deadlineUptimeMs || !stillValid()) {
            return null
        }
        val text = result.text ?: return null
        if (text.length > 4096) return null
        return FocusReadback.Sample(
            text = text.toString(),
            selectionStart = result.selectionStart,
            selectionEnd = result.selectionEnd,
            offset = result.offset,
        )
    }

    fun commitOnce(text: String) {
        check(Looper.myLooper() != Looper.getMainLooper())
        check(!Thread.currentThread().isInterrupted && currentBeforeDispatch())
        check(dispatched.compareAndSet(false, true))
        connection.commitText(text, 1, null)
    }
}

internal enum class FocusInputCommitStatus {
    COMMITTED_VERIFIED,
    COMMITTED_UNVERIFIED,
    UNAVAILABLE,
    FAILED,
}

internal data class FocusInputCommitOutcome(
    val status: FocusInputCommitStatus,
    val detail: String,
)

/**
 * 封装 API 33+ 无障碍 `InputMethod` 单次注入与局部回读判定，
 * 将“已尝试提交（含未通过回读）”与“尚未提交（可安全降级剪贴板）”彻底隔离。
 */
internal object FocusInputDispatcher33 {
    fun classifyOutcome(
        attempted: Boolean,
        before: FocusReadback.Sample?,
        after: FocusReadback.Sample?,
        inserted: String,
        error: Throwable? = null,
    ): FocusInputCommitOutcome {
        if (!attempted) {
            return if (error != null) {
                FocusInputCommitOutcome(
                    FocusInputCommitStatus.FAILED,
                    "API 33+ commitText 未触发：${error.message ?: error.javaClass.simpleName}",
                )
            } else {
                FocusInputCommitOutcome(
                    FocusInputCommitStatus.UNAVAILABLE,
                    "API 33+ 焦点输入句柄不可用",
                )
            }
        }
        val readback = FocusReadback.compare(before, after, inserted)
        return when (readback.kind) {
            FocusReadback.Kind.LOCAL_CONSISTENT -> FocusInputCommitOutcome(
                FocusInputCommitStatus.COMMITTED_VERIFIED,
                "API 33+ 无障碍输入法写入并局部回读一致",
            )

            FocusReadback.Kind.LOCAL_DIFFERENT -> FocusInputCommitOutcome(
                FocusInputCommitStatus.COMMITTED_UNVERIFIED,
                "API 33+ 已提交，局部回读存在差异（不再降级避免重复）",
            )

            FocusReadback.Kind.UNKNOWN -> FocusInputCommitOutcome(
                FocusInputCommitStatus.COMMITTED_UNVERIFIED,
                "API 33+ 已提交，局部回读结果不确定（${error?.message ?: "无充分采样"}）",
            )
        }
    }

    @TargetApi(33)
    suspend fun commitWithReadback(
        captureOnMain: suspend () -> FocusCapturedInput33?,
        text: String,
        readbackDelayMs: Long = 100L,
        readbackBudgetMs: Long = 600L,
    ): FocusInputCommitOutcome {
        val captured = captureOnMain()
            ?: return FocusInputCommitOutcome(FocusInputCommitStatus.UNAVAILABLE, "API 33+ 无障碍输入法未捕获到焦点连接")
        if (captured.snapshot.composition == FocusInputObservation.Composition.PRESENT) {
            return FocusInputCommitOutcome(FocusInputCommitStatus.UNAVAILABLE, "当前输入框处于输入法组合态，跳过无障碍直写")
        }
        val before = runCatching { captured.readBounded(SystemClock.uptimeMillis() + readbackBudgetMs) }.getOrNull()
        val error = runCatching { captured.commitOnce(text) }.exceptionOrNull()
        if (!captured.attempted) {
            return classifyOutcome(attempted = false, before = before, after = null, inserted = text, error = error)
        }
        delay(readbackDelayMs)
        val after = runCatching { captured.readBounded(SystemClock.uptimeMillis() + readbackBudgetMs) }.getOrNull()
        return classifyOutcome(attempted = true, before = before, after = after, inserted = text, error = error)
    }
}
