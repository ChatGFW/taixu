package top.wkbin.taixu.harness.bot.memory

import android.webkit.CookieManager
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.model.bot.Bot

private val KNOWN_WEB_DOMAINS = listOf(
    "Google Drive" to "https://drive.google.com",
    "Google Calendar" to "https://calendar.google.com",
    "Notion" to "https://www.notion.so",
    "Gmail" to "https://mail.google.com",
    "Outlook" to "https://outlook.live.com",
    "Slack" to "https://app.slack.com",
    "X" to "https://x.com",
    "GitHub" to "https://github.com",
    "飞书" to "https://www.feishu.cn",
    "小红书" to "https://www.xiaohongshu.com",
    "知乎" to "https://www.zhihu.com",
    "哔哩哔哩" to "https://www.bilibili.com",
)

internal suspend fun buildConnectorAwarenessSection(
    bot: Bot?,
    secretRepository: BotSecretRepository?,
    mcpServerRepository: McpServerRepository?,
): String {
    if (bot == null) return ""
    val allowedLower = bot.capabilityServerNames?.map { it.lowercase() }?.toSet()
    val browserAllowed = allowedLower == null || "browser" in allowedLower

    val secretVars = runCatching {
        secretRepository?.observeAll()?.first().orEmpty()
            .filter { meta ->
                meta.scopeBotId == bot.id ||
                    meta.requestedByBotId == bot.id ||
                    (meta.scopeBotId == null && !bot.isPrivate)
            }
            .map { meta -> "\$${BotSecretRepository.ENV_PREFIX}${meta.name}（${meta.purpose.ifBlank { "已加密凭据" }}）" }
    }.getOrDefault(emptyList())

    val activeMcp = runCatching {
        mcpServerRepository?.servers?.first().orEmpty()
            .filter { srv ->
                srv.isEnabled && !srv.isBuiltin &&
                    (allowedLower == null || srv.id.lowercase() in allowedLower || srv.name.lowercase() in allowedLower)
            }
            .map { "${it.name} (${it.id})" }
    }.getOrDefault(emptyList())

    val webLoggedSites = if (!browserAllowed) emptyList() else {
        KNOWN_WEB_DOMAINS.mapNotNull { (label, url) ->
            val ok = runCatching {
                val raw = CookieManager.getInstance().getCookie(url).orEmpty().trim()
                raw.length > 12 && raw.contains('=')
            }.getOrDefault(false)
            if (ok) "$label ($url)" else null
        }
    }

    if (secretVars.isEmpty() && activeMcp.isEmpty() && webLoggedSites.isEmpty() && !browserAllowed) {
        return ""
    }

    return buildString {
        if (activeMcp.isNotEmpty()) {
            appendLine("- 已连接应用 MCP：${activeMcp.joinToString("、")}")
        }
        if (secretVars.isNotEmpty()) {
            appendLine("- Shell/脚本可直接读取的已授权凭据环境变量（严禁打印明文）：${secretVars.joinToString("；")}")
        }
        if (webLoggedSites.isNotEmpty()) {
            appendLine("- 内置浏览器已保持登录态的站点（可直接用 browser.* 工具访问，无需向用户索要账号密码）：${webLoggedSites.joinToString("、")}")
        }
        if (browserAllowed) {
            appendLine("- 浏览器人机协作准则：操作网页遇到扫码登录、短信验证码、人机校验或支付确认页时，请立即调用 `browser.request_takeover`（传入清晰 `reason`）召唤用户人工接手，切勿盲目重复点击。")
        }
    }.trim()
}
