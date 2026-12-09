package top.wkbin.taixu.runtime.gui.selfcheck

import java.util.Locale

/**
 * 真机操控链路一键自检契约与诊断报告模型（借鉴 dsh-Go `TargetContract` / `PhoneSelfCheck`）。
 */
object PhoneSelfCheckContract {
    const val TARGET_ACTIVITY_CLASS = "top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckTargetActivity"
    const val EXTRA_RUN_ID = "top.wkbin.taixu.selfcheck.RUN_ID"
    const val EXTRA_FULL_MODE = "top.wkbin.taixu.selfcheck.FULL_MODE"

    const val MARKER_ID_NAME = "taixu_selfcheck_marker"
    const val COUNTER_ID_NAME = "taixu_selfcheck_counter"
    const val BUTTON_ID_NAME = "taixu_selfcheck_button"
    const val EDIT_ID_NAME = "taixu_selfcheck_edit"

    const val ASCII_TEXT = "TaiXu check 42"
    const val ZH_TEXT = "自检通过四二"

    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    fun validRunId(runId: String?): Boolean = runId != null && UUID_REGEX.matches(runId)

    fun markerToken(runId: String): String = "taixu-selfcheck:$runId"

    fun viewId(packageName: String, idName: String): String = "${packageName.trim()}:id/$idName"
}

enum class PhoneSelfCheckMode(val label: String) {
    MAIN_SCREEN("真机主屏"),
    VIRTUAL_DISPLAY("分身虚拟屏"),
}

enum class PhoneSelfCheckProfile(val label: String) {
    QUICK("快速链路自检"),
    FULL("完整全链路自检"),
}

enum class PhoneSelfCheckStage(val label: String) {
    PRIVILEGE_AND_SERVICE("前置权限与服务"),
    TARGET_LAUNCH("本地靶场拉起"),
    SCREENSHOT_CAPTURE("截屏采集与非黑帧"),
    UI_TREE_READ("控件树与标识核验"),
    LOCAL_OCR_PROBE("端侧 OCR 探针"),
    TAP_INJECTION("点击注入与计数闭环"),
    TEXT_INPUT_ASCII("英文文本输入与回读"),
    TEXT_INPUT_ZH("中文文本输入与回读"),
    CLEANUP("靶场清理收尾"),
}

enum class StageStatus(val badge: String) {
    PASS("通过"),
    WARN("告警"),
    FAIL("失败"),
    SKIPPED("跳过"),
}

data class PhoneSelfCheckItem(
    val stage: PhoneSelfCheckStage,
    val status: StageStatus,
    val detail: String,
    val durationMs: Long = 0L,
)

data class PhoneSelfCheckReport(
    val runId: String,
    val mode: PhoneSelfCheckMode,
    val profile: PhoneSelfCheckProfile,
    val overallPassed: Boolean,
    val totalDurationMs: Long,
    val items: List<PhoneSelfCheckItem>,
    val summary: String,
) {
    fun formatDiagnosticText(): String = buildString {
        appendLine("=== 太墟手机操控链路体检报告 ===")
        appendLine("模式：${mode.label} · 档位：${profile.label} · 总结果：${if (overallPassed) "通过" else "存在异常"}")
        appendLine("耗时：${totalDurationMs}ms · runId=${runId.take(8)}")
        appendLine("结论：$summary")
        items.forEach { item ->
            appendLine(String.format(Locale.ROOT, "- [%s] %s (%dms): %s", item.status.badge, item.stage.label, item.durationMs, item.detail))
        }
    }.trimEnd()
}
