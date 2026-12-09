package top.wkbin.taixu.runtime.gui

/**
 * 手机 GUI 安全敏感词与语义消歧词库（净室移植自 dsh-Go SensitiveWords）：
 * - 剥离按钮边缘的价格、数量、箭头噪声（如 `"确认支付 ¥23.50"`、`"发送(3)"`、`"去付款 >"`）；
 * - 区分真正产生外部/不可逆副作用的动作按钮与被动只读入口（如 `"支付宝"`、`"购买记录"`、`"支付明细"`、`"获取验证码"`、`"清空搜索历史"`、`"拆红包"`）；
 * - 英文控件启用词边界判定（如 `"buyer"` 不误触发 `"buy"`，`"payment history"` 不误触发 `"payment"`）。
 */
internal object GuiSafetyWords {
    private val CONFIRM_EDGE_WORDS: List<String> = listOf(
        "确认支付", "立即支付", "去付款", "塞钱进红包", "注销账号", "删除账号",
        "永久删除", "退出登录", "恢复出厂", "发红包", "发送", "发布", "提交",
        "支付", "付款", "购买", "下单", "转账", "汇款", "打款", "提现",
        "删除", "清空", "卸载", "注销", "授权", "格式化", "拨打",
    )

    private val IRREVERSIBLE_SHORT_WORDS: List<String> = listOf(
        "支付", "付款", "购买", "下单", "转账", "汇款", "打款", "提现",
        "删除", "清空", "卸载", "注销", "格式化", "恢复出厂",
    )

    private val PASSIVE_NOUN_AFTER: List<String> = listOf(
        "宝", "记录", "明细", "历史", "详情", "方式", "设置", "管理", "搜索",
    )

    private val NON_ACTION_EXEMPT_LABELS: Set<String> = setOf(
        "支付宝", "购买记录", "订单记录", "支付明细", "转账记录",
        "发送验证码", "获取验证码", "重新发送验证码",
        "清空搜索历史", "搜索历史", "删除搜索记录",
        "领红包", "拆红包",
    )

    private val CONFIRM_ID_WORDS: Set<String> = setOf(
        "send", "publish", "submit", "pay", "payment", "checkout", "purchase", "buy",
        "transfer", "delete", "uninstall", "logout", "signout",
        "unregister", "authorize", "dial",
    )

    private val CONFIRM_ENGLISH = (CONFIRM_ID_WORDS + setOf(
        "pay now", "confirm payment", "delete account", "post", "call", "log out", "sign out", "place order",
    )).map { word -> word to wholeWordRegex(word) }

    private val IRREVERSIBLE_ENGLISH = listOf(
        "pay", "payment", "purchase", "buy", "checkout", "transfer", "delete", "uninstall", "clear all",
        "place order",
    ).map { word ->
        word to Regex(
            wholeWordRegex(word).pattern + "(?!\\s+(?:history|details|method|methods|settings|record|records)\\b)",
            RegexOption.IGNORE_CASE,
        )
    }

    private val PASSIVE_EN_AFTER = Regex(
        "^\\s+(?:history|details|method|methods|settings|record|records)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val SECRET_WORDS: List<String> = listOf(
        "密码", "口令", "支付密码", "交易密码", "验证码", "动态码", "校验码", "安全码",
        "password", "passcode", "pin码", "verification code", "security code", "cvv", "cvc",
    )

    private val SECRET_ID_WORDS: Set<String> = setOf(
        "password", "passwd", "pwd", "passcode", "otp", "cvv", "cvc", "smscode", "verifycode", "authcode",
    )

    private val OTP_WORD = wholeWordRegex("otp")
    private val ONE_TIME_WORD = wholeWordRegex("one-time")
    private val ID_CAMEL_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val ID_SPLIT = Regex("[^A-Za-z0-9]+")

    // 剥离边缘的价格/数量/括号/方向符号，使 "确认支付 ¥23.50" 与 "去付款 >" 显露出动作边
    private val EDGE_NOISE = Regex(
        "^(?:[¥￥\$€£]\\s*)?\\d[\\d,.]*\\s*(?:元|块)?\\s+|" +
            "[\\s:：]*[(（\\[【]?\\s*(?:[¥￥\$€£]\\s*)?\\d[\\d,.]*\\s*(?:元|块|件|个)?\\s*[)）\\]】]?$|" +
            "[\\s>›»→·•…!！。,，:：]+$",
    )

    private const val SHORT_ZH_MAX = 12
    private const val SHORT_EN_MAX = 32

    fun detectConfirmWord(label: String? = null, resourceId: String? = null): String? {
        val cleaned = stripEdgeNoise(label?.trim().orEmpty())
        if (cleaned in NON_ACTION_EXEMPT_LABELS) return null
        if (cleaned.isNotEmpty()) {
            for (word in CONFIRM_EDGE_WORDS) {
                if (cleaned.startsWith(word)) {
                    val rest = cleaned.substring(word.length)
                    if (PASSIVE_NOUN_AFTER.none { rest.startsWith(it) }) return word
                }
                if (cleaned.endsWith(word)) return word
            }
            for ((word, pattern) in CONFIRM_ENGLISH) {
                for (match in pattern.findAll(cleaned)) {
                    if (match.range.first == 0) {
                        val rest = cleaned.substring(match.range.last + 1)
                        if (!PASSIVE_EN_AFTER.containsMatchIn(rest)) return word
                    } else if (match.range.last == cleaned.lastIndex) {
                        return word
                    }
                }
            }
            if (cleaned.length <= SHORT_ZH_MAX) {
                for (word in IRREVERSIBLE_SHORT_WORDS) {
                    var at = cleaned.indexOf(word)
                    while (at >= 0) {
                        val tail = cleaned.substring(at + word.length)
                        if (PASSIVE_NOUN_AFTER.none { tail.startsWith(it) }) return word
                        at = cleaned.indexOf(word, at + 1)
                    }
                }
            }
            if (cleaned.length <= SHORT_EN_MAX) {
                IRREVERSIBLE_ENGLISH.firstOrNull { (_, pattern) -> pattern.containsMatchIn(cleaned) }
                    ?.let { return it.first }
            }
        }
        return tokenizeId(resourceId).firstOrNull { it in CONFIRM_ID_WORDS }
    }

    fun isSecretField(label: String? = null, resourceId: String? = null, className: String? = null): Boolean {
        if (className?.contains("Password", ignoreCase = true) == true) return true
        val raw = label?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val lower = raw.lowercase()
            if (SECRET_WORDS.any { lower.contains(it) }) return true
            if (OTP_WORD.containsMatchIn(lower) || ONE_TIME_WORD.containsMatchIn(lower)) return true
        }
        return tokenizeId(resourceId).any { it in SECRET_ID_WORDS }
    }

    private fun stripEdgeNoise(raw: String): String {
        var cur = raw
        while (true) {
            val next = EDGE_NOISE.replace(cur, "").trim()
            if (next == cur || next.isEmpty()) return cur
            cur = next
        }
    }

    private fun tokenizeId(resourceId: String?): List<String> {
        val tail = resourceId?.substringAfterLast('/')?.trim().orEmpty()
        if (tail.isEmpty()) return emptyList()
        return ID_CAMEL_BOUNDARY.replace(tail, " ")
            .split(ID_SPLIT)
            .map { it.lowercase() }
            .filter { it.isNotEmpty() }
    }

    private fun wholeWordRegex(phrase: String): Regex = Regex(
        "(?<![\\p{L}\\p{N}_])" + phrase.split(' ').joinToString("\\s+") { Regex.escape(it) } + "(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )
}
