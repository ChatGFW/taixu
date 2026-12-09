package top.wkbin.taixu.runtime.diagnostics

/**
 * 脱敏无内容（content-free）系统 IME 事件记录（净室移植自 dsh-Go `SystemImeEvidence`）。
 *
 * 仅允许经过白名单与宿主 PID 鉴权后的结构化字段跨越边界，严禁透传原始日志文本或用户输入。
 */
data class SystemImeEvent(
    val timestamp: Long,
    val event: String,
    val fromUser: Boolean?,
    val reason: String,
    val origin: String,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "timestamp" to timestamp,
        "event" to event,
        "fromUser" to fromUser,
        "reason" to reason,
        "origin" to origin,
    )
}

/** 一次性权限/请求同意原语；取消时只撤回授权，不中断底层传输工作线程。 */
class SystemImeConsent {
    private var armed = false

    @Synchronized
    fun approveAndConsume(): Boolean {
        val current = armed
        armed = true
        return !current
    }

    @Synchronized
    fun consume(): Boolean {
        if (!armed) return false
        armed = false
        return true
    }

    @Synchronized
    fun allowed(): Boolean = armed

    @Synchronized
    fun cancel() {
        armed = false
    }
}

object SystemImeEvidence {
    const val DEFAULT_APP_PACKAGE = "top.wkbin.taixu"
    const val WINDOW_MS = 120_000L
    const val MAX_EVENTS = 64
    const val MAX_BYTES = 128 * 1024
    const val MAX_LINE_BYTES = 2048
    const val RUNTIME_MS = 1500L
    const val REQUEST_MAX_AGE_MS = 4000L

    val command: List<String> = listOf(
        "/system/bin/logcat",
        "-d",
        "-v",
        "epoch",
        "-t",
        "1000",
        "ImeTracker:I",
        "InputMethodManager:D",
        "RemoteInputConnectionImpl:W",
        "IInputConnectionWrapper:W",
        "*:S",
    )

    val REASONS: Set<String> = setOf(
        "SHOW_SOFT_INPUT",
        "SHOW_SOFT_INPUT_FROM_IME",
        "SHOW_AUTO_EDITOR_FORWARD_NAV",
        "SHOW_STATE_VISIBLE_FORWARD_NAV",
        "SHOW_STATE_ALWAYS_VISIBLE",
        "HIDE_SOFT_INPUT",
        "HIDE_SOFT_INPUT_FROM_IME",
        "HIDE_STATE_HIDDEN_FORWARD_NAV",
        "HIDE_ALWAYS_HIDDEN_STATE",
        "HIDE_WINDOW_LOST_FOCUS",
    )

    private val HEADER_REGEX = Regex(
        """^ *([0-9]{10,12})[.]([0-9]{3,9}) +([0-9]+) +[0-9]+ +[VDIWEF] +([A-Za-z]+) *: (.*)$""",
    )
    private val SHOW_REGEX = Regex(
        """^showSoftInput[(][)] view=.{1,1600} flags=[0-9]+(?: reason=[A-Z_]+)?$""",
    )
    private val HIDE_REGEX = Regex(
        """^hideSoftInputFromWindow[(][)] token=.{1,1600} flags=[0-9]+(?: reason=[A-Z_]+)?$""",
    )

    fun requestFresh(requestedAt: Long, now: Long): Boolean =
        requestedAt > 0L && requestedAt in (now - REQUEST_MAX_AGE_MS)..now

    fun parse(
        line: String,
        appPid: Int,
        capturedAt: Long,
        appPackage: String = DEFAULT_APP_PACKAGE,
    ): SystemImeEvent? {
        if (line.length > MAX_LINE_BYTES) return null
        val match = HEADER_REGEX.matchEntire(line) ?: return null
        val seconds = match.groupValues[1].toLongOrNull() ?: return null
        val millis = match.groupValues[2].take(3).toLongOrNull() ?: return null
        val timestamp = seconds * 1000L + millis
        if (timestamp !in (capturedAt - WINDOW_MS)..capturedAt) return null
        val pid = match.groupValues[3].toIntOrNull() ?: return null
        // 日志消息内的包名可被伪造，必须校验发射进程 PID 与目标宿主一致
        if (appPid <= 0 || pid != appPid) return null

        val tag = match.groupValues[4]
        val message = match.groupValues[5]
        if (tag == "ImeTracker") {
            val trackerRegex = Regex(
                "^${Regex.escape(appPackage)}:[A-Za-z0-9]+: onRequest(Show|Hide) at " +
                    "ORIGIN_(CLIENT|SERVER|IME) reason ([A-Z_]+)(?: fromUser (true|false))?$",
            )
            val request = trackerRegex.matchEntire(message) ?: return null
            val reason = request.groupValues[3].takeIf { it in REASONS } ?: return null
            return SystemImeEvent(
                timestamp = timestamp,
                event = if (request.groupValues[1] == "Show") "requestShow" else "requestHide",
                fromUser = request.groupValues[4].takeIf { it.isNotEmpty() }?.toBooleanStrictOrNull(),
                reason = reason,
                origin = "imeTracker",
            )
        }
        val event = when (tag) {
            "InputMethodManager" -> when {
                SHOW_REGEX.matches(message) -> "requestShow"
                HIDE_REGEX.matches(message) -> "requestHide"
                else -> return null
            }
            "RemoteInputConnectionImpl", "IInputConnectionWrapper" ->
                if (message == "Calling View.onInputConnectionClosed()") "connectionClosed" else return null
            else -> return null
        }
        return SystemImeEvent(
            timestamp = timestamp,
            event = event,
            fromUser = null,
            reason = "unknown",
            origin = if (tag == "InputMethodManager") "inputMethodManager" else "inputConnection",
        )
    }

    /** 二次校验提取结果，防止未约束字段回流至上层诊断链路。 */
    fun valid(event: SystemImeEvent, capturedAt: Long): Boolean =
        event.timestamp in (capturedAt - WINDOW_MS)..capturedAt && when (event.origin) {
            "imeTracker" -> event.event in REQUEST_EVENTS && event.reason in REASONS
            "inputMethodManager" -> event.event in REQUEST_EVENTS && event.fromUser == null && event.reason == "unknown"
            "inputConnection" -> event.event == "connectionClosed" && event.fromUser == null && event.reason == "unknown"
            else -> false
        }

    private val REQUEST_EVENTS = setOf("requestShow", "requestHide")
}
