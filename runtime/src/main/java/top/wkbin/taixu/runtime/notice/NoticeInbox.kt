package top.wkbin.taixu.runtime.notice

import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import top.wkbin.taixu.runtime.gui.GuiSafetyWords
import top.wkbin.taixu.runtime.gui.ScreenPiiMasker

/**
 * 通知使用权准入栅栏：
 * 只有当用户显式开启开关 + 系统授予通知使用权 + 设备处于已解锁状态时，才允许读取通知正文字段。
 */
data class NoticeAccess(
    val enabled: Boolean,
    val granted: Boolean,
    val unlocked: Boolean,
) {
    val open: Boolean get() = enabled && granted && unlocked
}

enum class NoticeBinding {
    UNBIND,
    REBIND,
    KEEP,
}

fun noticeBinding(access: NoticeAccess, connected: Boolean): NoticeBinding = when {
    connected && !access.open -> NoticeBinding.UNBIND
    !connected && access.open -> NoticeBinding.REBIND
    else -> NoticeBinding.KEEP
}

/**
 * 系统通知隐私与噪音过滤器（净室移植自 dsh-Go `NoticeFilter`）：
 * - 拒绝常驻、前台服务以及媒体/通话/闹钟/导航/计时/进度条类通知；
 * - 对单字段及跨字段拼接文本执行 NFKC 归一化、不可见字符清除，并拦截各类验证码/OTP/密码凭据；
 * - 合规内容经按码点安全截断（≤ 500）与 [ScreenPiiMasker] 脱敏后才允许进入内存收件箱。
 */
object NoticeFilter {
    private val BLOCKED_CATEGORIES = setOf(
        "transport",
        "call",
        "missed_call",
        "alarm",
        "navigation",
        "stopwatch",
        "timer",
        "progress",
        "service",
    )
    private val INVISIBLE_CHARS = Regex("[\\p{Cc}\\p{Cf}&&[^\\t\\n\\r]]")
    private val WHITESPACE = Regex("[\\s\\p{Z}]+")
    private val SEPARATORS = Regex("[\\t\\n\\r]+")
    private val EXTRA_SECRET_TERMS = listOf(
        "驗證碼", "密碼", "校驗碼", "動態碼", "安全碼", "登入碼", "登录码", "認證碼", "认证码",
        "取件码", "核销码", "授权码",
    )
    private val CREDENTIAL_PATTERN = Regex(
        """(?i)\b(?:security|login|sign[ -]?in|authentication|confirmation|verification)\s+code\b|\bone\s+time\b|\bcode\b.{0,24}\b\d{4,8}\b|\b\d{4,8}\b.{0,24}\b(?:code|verify|pin)\b|\bcode\b.{0,24}\b\d{3}[ -]\d{3}\b|\bcode\b.{0,24}\b(?=[a-z0-9]{4,10}\b)(?=[a-z]*\d)[a-z\d]*[a-z][a-z\d]*\b""",
    )

    fun acceptsCategory(category: String?, ongoing: Boolean, foreground: Boolean): Boolean =
        !ongoing && !foreground && category?.lowercase() !in BLOCKED_CATEGORIES

    fun segment(fields: List<CharSequence?>, maxCodePoints: Int = 500): String? {
        val parts = LinkedHashSet<String>()
        for (raw in fields) {
            if (raw == null) continue
            val plain = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            val clean = INVISIBLE_CHARS.replace(plain, "")
            val text = WHITESPACE.replace(clean, " ").trim()
            val compact = SEPARATORS.replace(clean, "")
            if (containsSecret(text, compact)) return null
            if (text.isNotEmpty()) parts += text
        }
        val joinedDisplay = parts.joinToString(" · ")
        if (joinedDisplay.isEmpty()) return null
        // 防跨字段拆分绕过（例如标题 "你的验证码"，正文 "123456"）
        val joinedCompact = SEPARATORS.replace(joinedDisplay, "").replace(" · ", "")
        if (containsSecret(joinedDisplay, joinedCompact)) return null

        val masked = ScreenPiiMasker.mask(joinedDisplay)
        val cpCount = masked.codePointCount(0, masked.length).coerceAtMost(maxCodePoints)
        return masked.substring(0, masked.offsetByCodePoints(0, cpCount))
    }

    private fun containsSecret(text: String, compact: String): Boolean {
        if (GuiSafetyWords.isSecretField(label = text) || GuiSafetyWords.isSecretField(label = compact)) {
            return true
        }
        if (EXTRA_SECRET_TERMS.any { term -> text.contains(term) || compact.contains(term) }) {
            return true
        }
        return CREDENTIAL_PATTERN.containsMatchIn(text) || CREDENTIAL_PATTERN.containsMatchIn(compact)
    }
}

/** 匿名化 notification key 摘要器，避免在内存中长期保存原始 Android 通知键或会话键。 */
class NoticeIds(secret: ByteArray) {
    private val keySpec = SecretKeySpec(secret.copyOf(), "HmacSHA256")

    fun digest(domain: String, value: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(keySpec) }
        val bytes = mac.doFinal("$domain\u0000$value".toByteArray(Charsets.UTF_8))
        val hex = CharArray(bytes.size * 2)
        val alphabet = "0123456789abcdef"
        bytes.forEachIndexed { idx, b ->
            val v = b.toInt() and 0xFF
            hex[idx * 2] = alphabet[v ushr 4]
            hex[idx * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hex)
    }
}

/**
 * 纯内存系统通知收件箱（线程安全，带 LRU 容量上限与 TTL 过期清理，不落盘）。
 */
class NoticeInbox(
    private val maxEntries: Int = 64,
    private val maxSegmentsPerEntry: Int = 8,
    private val ttlMs: Long = 30L * 60L * 1000L,
) {
    data class Segment(
        val text: String,
        val postedAtMs: Long,
    )

    data class ItemView(
        val packageName: String,
        val appLabel: String,
        val anonKey: String,
        val latestAtMs: Long,
        val segments: List<Segment>,
    )

    private data class MutableEntry(
        val packageName: String,
        val appLabel: String,
        val anonKey: String,
        var updatedAtMs: Long,
        val segments: ArrayDeque<Segment> = ArrayDeque(),
    )

    private val entries = linkedMapOf<String, MutableEntry>()

    @Synchronized
    fun add(
        packageName: String,
        appLabel: String,
        anonKey: String,
        postedAtMs: Long,
        text: String,
        nowMs: Long = postedAtMs,
    ): Boolean {
        pruneExpiredLocked(nowMs)
        val existing = entries.remove(anonKey)
        val entry = existing ?: MutableEntry(
            packageName = packageName.trim(),
            appLabel = appLabel.trim(),
            anonKey = anonKey,
            updatedAtMs = postedAtMs,
        )
        entry.updatedAtMs = maxOf(entry.updatedAtMs, postedAtMs)
        if (entry.segments.lastOrNull()?.text != text) {
            while (entry.segments.size >= maxSegmentsPerEntry) {
                entry.segments.removeFirst()
            }
            entry.segments.addLast(Segment(text = text, postedAtMs = postedAtMs))
        }
        entries[anonKey] = entry
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
        return true
    }

    @Synchronized
    fun remove(anonKey: String): Boolean = entries.remove(anonKey) != null

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(nowMs: Long = System.currentTimeMillis()): Int {
        pruneExpiredLocked(nowMs)
        return entries.size
    }

    @Synchronized
    fun snapshot(
        packageFilter: String? = null,
        limit: Int = 20,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ItemView> {
        pruneExpiredLocked(nowMs)
        val filter = packageFilter?.trim()?.takeIf { it.isNotEmpty() }
        return entries.values
            .toList()
            .asReversed()
            .asSequence()
            .filter { filter == null || it.packageName.equals(filter, ignoreCase = true) }
            .take(limit.coerceIn(1, 50))
            .map {
                ItemView(
                    packageName = it.packageName,
                    appLabel = it.appLabel.ifBlank { it.packageName },
                    anonKey = it.anonKey,
                    latestAtMs = it.updatedAtMs,
                    segments = it.segments.toList(),
                )
            }
            .toList()
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        if (ttlMs <= 0L) return
        val iter = entries.values.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (nowMs - item.updatedAtMs > ttlMs) {
                iter.remove()
            }
        }
    }
}
