package top.wkbin.taixu.core.model

/** 太墟·小玄猫情绪枚举。 */
enum class XuanCatMood(val label: String) {
    IDLE("待机"),
    THINKING("思索"),
    WORKING("执行"),
    LISTENING("聆听"),
    HAPPY("开心"),
    ALERT("警觉"),
    SLEEPING("打盹"),
}

/** 悬浮小玄猫呈现形态。 */
enum class XuanCatDisplayMode(val id: String, val label: String) {
    ISLAND("island", "顶部灵动岛"),
    PET("pet", "侧边贴边桌宠"),
    BOTH("both", "二合一（灵动岛+桌宠）"),
    ;

    companion object {
        fun fromId(id: String?): XuanCatDisplayMode =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: ISLAND
    }
}

/** 驱动小玄猫视觉与胶囊文本的统一快照。 */
data class XuanCatState(
    val mood: XuanCatMood,
    val statusText: String,
    val detailText: String = "",
    val active: Boolean = false,
    val hiddenForCapture: Boolean = false,
)

/**
 * 纯函数映射全局任务 / 对话 / VAD / 撸猫反馈到小玄猫情绪与文案。
 */
fun resolveXuanCatState(
    workflowActive: Boolean,
    workflowPhaseName: String?,
    workflowStepLabel: String?,
    workflowOverlayVisible: Boolean,
    agentRunning: Boolean,
    agentThinking: Boolean,
    agentStatus: String?,
    vadSpeaking: Boolean,
    pettingBoost: Boolean,
    hideDuringCapture: Boolean,
    hourOfDay: Int,
    pendingApprovalsCount: Int = 0,
    isOverlay: Boolean = false,
): XuanCatState {
    val hiddenForCapture = hideDuringCapture && !workflowOverlayVisible
    val step = workflowStepLabel?.trim().orEmpty()
    val status = agentStatus?.trim().orEmpty()
    val phase = workflowPhaseName?.trim()?.uppercase().orEmpty()

    return when {
        vadSpeaking -> XuanCatState(
            mood = XuanCatMood.LISTENING,
            statusText = "小玄猫正在聆听",
            detailText = "语音活动检测已捕获人声",
            active = true,
            hiddenForCapture = hiddenForCapture,
        )
        pendingApprovalsCount > 0 -> XuanCatState(
            mood = XuanCatMood.ALERT,
            statusText = if (pendingApprovalsCount == 1) "等你批准喵" else "有 $pendingApprovalsCount 项待批准",
            detailText = "点击回到太墟查看并批准",
            active = true,
            hiddenForCapture = hiddenForCapture,
        )
        workflowActive || phase == "FAILED" || phase == "CANCELLED" || phase == "SUCCESS" -> when (phase) {
            "FAILED" -> XuanCatState(
                mood = XuanCatMood.ALERT,
                statusText = "任务受阻喵",
                detailText = step.ifEmpty { "请回到太墟查看执行细节" },
                active = false,
                hiddenForCapture = hiddenForCapture,
            )
            "CANCELLED" -> XuanCatState(
                mood = XuanCatMood.ALERT,
                statusText = "任务已中止",
                detailText = step,
                active = false,
                hiddenForCapture = hiddenForCapture,
            )
            "SUCCESS" -> XuanCatState(
                mood = XuanCatMood.HAPPY,
                statusText = "任务圆满完成",
                detailText = step,
                active = false,
                hiddenForCapture = hiddenForCapture,
            )
            "ACTING" -> XuanCatState(
                mood = XuanCatMood.WORKING,
                statusText = step.ifEmpty { "执行屏幕操作中…" },
                detailText = status,
                active = true,
                hiddenForCapture = hiddenForCapture,
            )
            else -> XuanCatState(
                mood = XuanCatMood.THINKING,
                statusText = step.ifEmpty { "太墟推演中…" },
                detailText = status,
                active = true,
                hiddenForCapture = hiddenForCapture,
            )
        }
        agentThinking -> XuanCatState(
            mood = XuanCatMood.THINKING,
            statusText = status.ifEmpty { "小玄猫深度思索中…" },
            active = true,
            hiddenForCapture = hiddenForCapture,
        )
        agentRunning -> XuanCatState(
            mood = XuanCatMood.WORKING,
            statusText = status.ifEmpty { "正在推进任务…" },
            active = true,
            hiddenForCapture = hiddenForCapture,
        )
        pettingBoost -> XuanCatState(
            mood = XuanCatMood.HAPPY,
            statusText = "喵～",
            detailText = "随时准备协助你",
            active = false,
            hiddenForCapture = hiddenForCapture,
        )
        hourOfDay in 0..5 && !isOverlay -> XuanCatState(
            mood = XuanCatMood.SLEEPING,
            statusText = "夜深啦，小玄猫打盹待命中…",
            active = false,
            hiddenForCapture = hiddenForCapture,
        )
        hourOfDay in 0..4 && isOverlay -> XuanCatState(
            mood = XuanCatMood.SLEEPING,
            statusText = "夜深待命中…",
            active = false,
            hiddenForCapture = hiddenForCapture,
        )
        else -> XuanCatState(
            mood = XuanCatMood.IDLE,
            statusText = "待命中",
            active = false,
            hiddenForCapture = hiddenForCapture,
        )
    }
}
