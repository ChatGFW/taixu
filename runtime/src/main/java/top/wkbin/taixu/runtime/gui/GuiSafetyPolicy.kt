package top.wkbin.taixu.runtime.gui

import java.util.Locale

/**
 * 手机 GUI 自动化原生安全围栏规则（纯 Kotlin，可直接在 JVM 单测验证）。
 *
 * 在原生执行层兜底防 Prompt Injection：
 * - 拦截系统敏感页面（无障碍、开发者选项、权限弹窗、应用安装器、OEM 安全中心）；
 * - 识别密码 / 验证码 / 支付密文输入框并在日志与 HUD 中强制掩码；
 * - 区分三档确认策略与高危解锁开关。
 */
enum class GuiSafetyMode(val wire: String) {
    /** 每次敏感写操作都需要确认。 */
    ASK("ask"),

    /** 本轮任务内允许一次后放行后续普通操作。 */
    TASK("task"),

    /** 自动放行普通写操作；受保护页面与秘密输入框硬规则依然生效。 */
    ALWAYS("always"),
}

data class GuiSafetyUnlocks(
    val allowSystemPages: Boolean = false,
    val allowSecretFields: Boolean = false,
    val allowOwnApp: Boolean = false,
) {
    fun lifts(previous: GuiSafetyUnlocks): Boolean =
        (allowSystemPages && !previous.allowSystemPages) ||
            (allowSecretFields && !previous.allowSecretFields) ||
            (allowOwnApp && !previous.allowOwnApp)
}

enum class GuiSafetyVerdictKind {
    ALLOW,
    REQUIRE_CONFIRM,
    BLOCK_PROTECTED_PAGE,
    BLOCK_OWN_APP,
    BLOCK_SECRET_FIELD,
}

data class GuiSafetyVerdict(
    val kind: GuiSafetyVerdictKind,
    val reason: String? = null,
    val matchedTerm: String? = null,
) {
    val allowed: Boolean get() = kind == GuiSafetyVerdictKind.ALLOW
    val blocked: Boolean
        get() = kind == GuiSafetyVerdictKind.BLOCK_PROTECTED_PAGE ||
            kind == GuiSafetyVerdictKind.BLOCK_OWN_APP ||
            kind == GuiSafetyVerdictKind.BLOCK_SECRET_FIELD
}

class GuiSafetyBlockedException(val verdict: GuiSafetyVerdict) :
    SecurityException(verdict.reason ?: "操作被安全围栏拦截")

object GuiSafetyRules {
    const val SECRET_MASK = "••••"

    val PROTECTED_PACKAGES: Set<String> = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.oplus.packageinstaller",
        "com.coloros.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.systemui",
        "com.android.settings.intelligence",
        "com.lbe.security.miui",
        "com.miui.securitycenter",
        "com.miui.securityadd",
        "com.miui.securitycore",
        "com.coloros.securitypermission",
        "com.oplus.securitypermission",
        "com.coloros.safecenter",
        "com.oplus.safecenter",
        "com.iqoo.secure",
        "com.vivo.permissionmanager",
        "com.vivo.safecenter",
        "com.huawei.systemmanager",
        "com.hihonor.systemmanager",
        "com.huawei.securitymgr",
        "com.huawei.security",
        "com.hihonor.security",
        "com.samsung.android.lool",
        "com.samsung.android.sm",
        "com.samsung.accessibility",
    )

    val SETTINGS_PACKAGES: Set<String> = setOf(
        "com.android.settings",
        "com.miui.settings",
        "com.coloros.settings",
        "com.oplus.settings",
        "com.vivo.settings",
        "com.huawei.settings",
        "com.hihonor.settings",
        "com.samsung.android.settings",
    )

    val PROTECTED_TITLE_WORDS: List<String> = listOf(
        "无障碍",
        "辅助功能",
        "开发者选项",
        "开发人员选项",
        "设备管理",
        "权限",
        "安装未知应用",
        "未知来源",
        "安装外部来源",
        "特殊应用权限",
        "锁屏",
        "屏幕锁定",
        "密码",
        "指纹",
        "人脸",
        "生物识别",
        "安全",
        "隐私",
        "Accessibility",
        "Developer options",
        "Device admin",
        "Permission",
        "Install unknown",
        "Security",
        "Privacy",
    )

    val SECRET_FIELD_WORDS: List<String> = listOf(
        "密码",
        "口令",
        "支付密码",
        "交易密码",
        "验证码",
        "动态码",
        "校验码",
        "password",
        "passcode",
        "pin码",
        "otp",
        "verification code",
        "security code",
        "cvv",
        "cvc",
    )

    val SENSITIVE_CONFIRM_WORDS: List<String> = listOf(
        "确认支付",
        "立即支付",
        "去付款",
        "付款",
        "转账",
        "汇款",
        "打款",
        "提现",
        "注销账号",
        "删除账号",
        "永久删除",
        "卸载",
        "格式化",
        "恢复出厂",
        "授权",
        "transfer",
        "pay now",
        "confirm payment",
        "delete account",
        "uninstall",
    )

    fun isProtectedPage(
        packageName: String?,
        titles: List<String>,
        locale: Locale = Locale.getDefault(),
    ): Boolean {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (pkg in PROTECTED_PACKAGES) return true
        if (pkg !in SETTINGS_PACKAGES) return false
        // 标题白名单仅覆盖英文与简体中文；繁中/其他语言环境下整页保守拦截设置应用，避免漏拦高危子页
        if (!supportsSettingsTitles(locale)) return true
        return titles.any { title ->
            PROTECTED_TITLE_WORDS.any { keyword -> title.contains(keyword, ignoreCase = true) }
        }
    }

    internal fun supportsSettingsTitles(locale: Locale?): Boolean {
        if (locale == null) return false
        if (locale.language == "en") return true
        if (locale.language != "zh") return false
        if (locale.country in listOf("TW", "HK", "MO")) return false
        return locale.script.isEmpty() || locale.script == "Hans"
    }

    /** 仅凭系统 SearchView 类名或输入法 Search 动作识别搜索框，不轻信第三方文字伪装。 */
    fun isSearchInput(className: String?, imeSearch: Boolean = false): Boolean = imeSearch || when (className) {
        "android.widget.SearchView",
        "android.widget.SearchView\$SearchAutoComplete",
        "androidx.appcompat.widget.SearchView",
        "androidx.appcompat.widget.SearchView\$SearchAutoComplete",
        "android.support.v7.widget.SearchView",
        "android.support.v7.widget.SearchView\$SearchAutoComplete",
        -> true
        else -> false
    }

    fun isSecretField(
        label: String? = null,
        resourceId: String? = null,
        className: String? = null,
    ): Boolean = GuiSafetyWords.isSecretField(label = label, resourceId = resourceId, className = className)

    fun detectSensitiveConfirmWord(label: String? = null, resourceId: String? = null): String? =
        GuiSafetyWords.detectConfirmWord(label = label, resourceId = resourceId)

    /**
     * 仅提取顶部标题区域的静态文本，避免把设置首页滚动列表里的内容项误判成页面标题。
     */
    fun extractTopTitles(nodes: List<GuiNode>, screenHeight: Int, limit: Int = 8): List<String> {
        if (nodes.isEmpty() || screenHeight <= 0) return emptyList()
        val thresholdY = (screenHeight * 0.22f).toInt()
        val out = ArrayList<String>(limit)
        for (node in nodes) {
            if (out.size >= limit) break
            if (node.editable || node.scrollable) continue
            if (node.bounds.centerY() > thresholdY) continue
            val text = node.text.ifBlank { node.contentDesc }.trim()
            if (text.isNotBlank()) out += text
        }
        return out
    }
}
