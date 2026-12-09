package top.wkbin.taixu.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * 聊天消息气泡「仅视觉遮挡、不改原文」凭据掩码器（净室移植自 dsh-Go secret_mask）：
 * - 对用户已发送消息中的常见 API Key / Token / JWT / PEM 私钥块 / URL 内嵌密码进行 1:1 等长字符掩码
 *   （保留前 8 位或 PEM 首尾声明行，正文中除换行外以 `*` 遮蔽）；
 * - 绝不篡改底层存储原文、剪贴板复制内容、重新编辑内容或发往模型的提示词上下文。
 */
internal object ChatSecretMasker {
    private val TOKEN_PATTERN = Regex(
        "(?<![A-Za-z0-9_-])(?:" +
            "sk-(?:ant|proj|svcacct|live|test)-[A-Za-z0-9_-]{12,}" +
            "|sk-[A-Za-z0-9_-]{20,}" +
            "|AIza[0-9A-Za-z_-]{20,}" +
            "|gh[pousr]_[A-Za-z0-9]{20,}" +
            "|github_pat_[A-Za-z0-9_]{20,}" +
            "|glpat-[A-Za-z0-9_-]{16,}" +
            "|npm_[A-Za-z0-9]{20,}" +
            "|hf_[A-Za-z0-9]{20,}" +
            "|xox[baprs]-[A-Za-z0-9-]{16,}" +
            "|(?:AKIA|ASIA|LTAI|AKID)[A-Z0-9]{12,}" +
            "|(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{16,}" +
            "|whsec_[A-Za-z0-9+/=]{16,}" +
            "|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}" +
            ")(?![A-Za-z0-9_-])",
    )

    private val PEM_BLOCK_PATTERN = Regex(
        "(-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY-----)([\\s\\S]{1,16384}?)(-----END [A-Z0-9 ]{0,40}PRIVATE KEY-----)",
    )

    private val URL_PASSWORD_PATTERN = Regex(
        "([a-z][a-z0-9+.-]*://[^\\s/:@?#]+:)([^\\s/@?#]+)(@[^\\s/?#]+)",
        RegexOption.IGNORE_CASE,
    )

    private const val PREFIX_VISIBLE = 8

    fun maskPreservingLength(text: String): String {
        if (text.length < 12) return text
        var result = PEM_BLOCK_PATTERN.replace(text) { m ->
            val head = m.groupValues[1]
            val body = m.groupValues[2]
            val tail = m.groupValues[3]
            val maskedBody = buildString(body.length) {
                for (ch in body) {
                    append(if (ch == '\n' || ch == '\r') ch else '*')
                }
            }
            "$head$maskedBody$tail"
        }
        result = URL_PASSWORD_PATTERN.replace(result) { m ->
            "${m.groupValues[1]}${"*".repeat(m.groupValues[2].length)}${m.groupValues[3]}"
        }
        result = TOKEN_PATTERN.replace(result) { m ->
            val raw = m.value
            val visible = raw.take(minOf(PREFIX_VISIBLE, raw.length))
            val hiddenCount = (raw.length - visible.length).coerceAtLeast(0)
            visible + "*".repeat(hiddenCount)
        }
        return result
    }
}

/** 先在原文定位 @能力 实体（避免 URL 密码脱敏后的 `*@host` 误高亮），再对渲染层执行凭据视觉遮挡。 */
internal fun formatUserBubbleText(
    rawText: String,
    knownNames: List<String>,
    mentionColor: Color,
    mentionBg: Color,
): AnnotatedString {
    val maskedText = ChatSecretMasker.maskPreservingLength(rawText)
    if (!rawText.contains("@")) return AnnotatedString(maskedText)
    val builder = AnnotatedString.Builder(maskedText)
    val regex = buildMentionRegex(knownNames)
    for (match in regex.findAll(rawText)) {
        val range = match.range
        builder.addStyle(
            SpanStyle(
                color = mentionColor,
                fontWeight = FontWeight.Medium,
                background = mentionBg,
            ),
            range.first,
            range.last + 1,
        )
    }
    return builder.toAnnotatedString()
}
