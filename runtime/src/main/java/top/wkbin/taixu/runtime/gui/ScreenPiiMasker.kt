package top.wkbin.taixu.runtime.gui

/**
 * 屏幕视觉树/OCR 敏感卡证号码脱敏器（净室移植自 dsh-Go ScreenMask）：
 * 在屏幕文本发往远端模型或写入日志前，对通过校验和的 18 位中国居民身份证号与
 * 15~19 位银行卡号进行不可逆尾四位脱敏；订单号/快递运单号等业务上下文不误伤。
 */
object ScreenPiiMasker {
    private val RESIDENT_ID_REGEX = Regex(
        "(?<![0-9A-Za-z])[1-9][0-9]{5}(?:19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[0-9]{3}[0-9Xx](?![0-9A-Za-z])",
    )
    private val CARD_NUMBER_REGEX = Regex(
        "(?<![0-9A-Za-z])[0-9](?:[ -]?[0-9]){14,18}(?![0-9A-Za-z])",
    )
    private val NON_CARD_CONTEXT = listOf(
        "订单", "单号", "运单", "物流", "快递", "编号", "流水", "交易号", "条码", "序列号", "No.", "NO.",
    )
    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)

    fun mask(text: String): String {
        if (text.length < 15 || text.count { it.isDigit() } < 15) return text
        val afterIds = RESIDENT_ID_REGEX.replace(text) { match ->
            if (isValidResidentId(match.value)) {
                "«身份证 ****${match.value.takeLast(4).uppercase()}»"
            } else {
                match.value
            }
        }
        return CARD_NUMBER_REGEX.replace(afterIds) { match ->
            val digits = match.value.filter { it.isDigit() }
            val lookbehind = afterIds.substring(maxOf(0, match.range.first - 8), match.range.first)
            if (digits.length in 15..19 &&
                isValidLuhnCard(digits) &&
                NON_CARD_CONTEXT.none { lookbehind.contains(it) }
            ) {
                "«银行卡 ****${digits.takeLast(4)}»"
            } else {
                match.value
            }
        }
    }

    /** GB 11643 / ISO 7064 MOD 11-2 居民身份证校验码验证。 */
    fun isValidResidentId(id: String): Boolean {
        if (id.length != 18) return false
        var sum = 0
        for (i in 0 until 17) {
            val digit = id[i] - '0'
            if (digit !in 0..9) return false
            sum += digit * ID_WEIGHTS[i]
        }
        val expected = "10X98765432"[sum % 11]
        return id[17].uppercaseChar() == expected
    }

    /** Luhn 模 10 算法验证银行卡号。 */
    fun isValidLuhnCard(digits: String): Boolean {
        if (digits.length < 13 || digits.any { it !in '0'..'9' }) return false
        var sum = 0
        var doubleNext = false
        for (i in digits.lastIndex downTo 0) {
            var d = digits[i] - '0'
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }
}
