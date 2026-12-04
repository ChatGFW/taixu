package top.wkbin.taixu.ui.bot

import android.webkit.CookieManager
import androidx.compose.runtime.Immutable

internal enum class BotConnectorCategory(val title: String) {
    PRODUCTIVITY("效率"),
    COMMUNICATION("通信"),
    DEV_DESIGN("开发与设计"),
    WEB_SESSION("网页账号授权"),
}

@Immutable
internal data class BotConnectorSpec(
    val id: String,
    val name: String,
    val badgeText: String,
    val badgeColorHex: String,
    val category: BotConnectorCategory,
    val summary: String,
    val secretEnvKey: String? = null,
    val tokenLabel: String = "API Token / 访问令牌",
    val defaultMcpUrl: String = "",
    val webLoginUrl: String? = null,
)

internal object BotConnectorCatalog {
    val all: List<BotConnectorSpec> = listOf(
        // 效率
        BotConnectorSpec(
            id = "conn_gdrive",
            name = "Google Drive",
            badgeText = "GD",
            badgeColorHex = "#10B981",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "检索云端文档、表格与目录，支持网页登录态或 MCP 令牌接入",
            secretEnvKey = "GOOGLE_DRIVE_TOKEN",
            tokenLabel = "OAuth Access Token / MCP Bearer",
            webLoginUrl = "https://drive.google.com",
        ),
        BotConnectorSpec(
            id = "conn_gcal",
            name = "Google Calendar",
            badgeText = "31",
            badgeColorHex = "#2563EB",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "读取日程安排、创建会议提醒与空闲时段查询",
            secretEnvKey = "GOOGLE_CALENDAR_TOKEN",
            webLoginUrl = "https://calendar.google.com",
        ),
        BotConnectorSpec(
            id = "conn_notion",
            name = "Notion",
            badgeText = "N",
            badgeColorHex = "#1E293B",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "读写知识库页面与数据库，支持官方 MCP 或网页会话授权",
            secretEnvKey = "NOTION_TOKEN",
            tokenLabel = "Notion Integration Token (ntn_...)",
            defaultMcpUrl = "https://mcp.notion.com/mcp",
            webLoginUrl = "https://www.notion.so/login",
        ),
        BotConnectorSpec(
            id = "conn_atlassian",
            name = "Atlassian",
            badgeText = "A",
            badgeColorHex = "#0284C7",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "连接 Jira 工单与 Confluence 团队知识文档",
            secretEnvKey = "ATLASSIAN_API_TOKEN",
            defaultMcpUrl = "https://mcp.atlassian.com/v1/sse",
            webLoginUrl = "https://id.atlassian.com",
        ),
        BotConnectorSpec(
            id = "conn_gsheets",
            name = "Google Sheets",
            badgeText = "表",
            badgeColorHex = "#059669",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "读取与更新在线电子表格数据、汇总统计报表",
            secretEnvKey = "GOOGLE_SHEETS_TOKEN",
            webLoginUrl = "https://docs.google.com/spreadsheets",
        ),
        BotConnectorSpec(
            id = "conn_gdocs",
            name = "Google Docs",
            badgeText = "文",
            badgeColorHex = "#3B82F6",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "撰写、审阅与整理在线协作文档",
            secretEnvKey = "GOOGLE_DOCS_TOKEN",
            webLoginUrl = "https://docs.google.com/document",
        ),
        BotConnectorSpec(
            id = "conn_feishu",
            name = "飞书 Feishu",
            badgeText = "飞",
            badgeColorHex = "#0EA5E9",
            category = BotConnectorCategory.PRODUCTIVITY,
            summary = "接入飞书云文档、多维表格与群机器人通知",
            secretEnvKey = "FEISHU_APP_TOKEN",
            tokenLabel = "飞书 Tenant / User Access Token",
            webLoginUrl = "https://www.feishu.cn",
        ),
        // 通信
        BotConnectorSpec(
            id = "conn_gmail",
            name = "Gmail",
            badgeText = "M",
            badgeColorHex = "#EA4335",
            category = BotConnectorCategory.COMMUNICATION,
            summary = "检索邮件线程、起草回复与重要邮件摘要",
            secretEnvKey = "GMAIL_ACCESS_TOKEN",
            webLoginUrl = "https://mail.google.com",
        ),
        BotConnectorSpec(
            id = "conn_outlook",
            name = "Outlook",
            badgeText = "O",
            badgeColorHex = "#0078D4",
            category = BotConnectorCategory.COMMUNICATION,
            summary = "管理 Microsoft 365 邮件收发与日历协同",
            secretEnvKey = "OUTLOOK_ACCESS_TOKEN",
            webLoginUrl = "https://outlook.live.com",
        ),
        BotConnectorSpec(
            id = "conn_slack",
            name = "Slack",
            badgeText = "S",
            badgeColorHex = "#7C3AED",
            category = BotConnectorCategory.COMMUNICATION,
            summary = "同步频道讨论、检索历史消息与自动播报进度",
            secretEnvKey = "SLACK_BOT_TOKEN",
            tokenLabel = "Slack Bot Token (xoxb-...)",
            webLoginUrl = "https://app.slack.com",
        ),
        BotConnectorSpec(
            id = "conn_x",
            name = "X (Twitter)",
            badgeText = "X",
            badgeColorHex = "#0F172A",
            category = BotConnectorCategory.COMMUNICATION,
            summary = "通过网页登录态或 API 追踪动态、搜索热点话题",
            secretEnvKey = "X_BEARER_TOKEN",
            webLoginUrl = "https://x.com",
        ),
        BotConnectorSpec(
            id = "conn_teams",
            name = "Microsoft Teams",
            badgeText = "T",
            badgeColorHex = "#4F46E5",
            category = BotConnectorCategory.COMMUNICATION,
            summary = "接入团队频道通知、会议纪要与协作消息",
            secretEnvKey = "TEAMS_ACCESS_TOKEN",
            webLoginUrl = "https://teams.microsoft.com",
        ),
        // 开发与设计
        BotConnectorSpec(
            id = "conn_github",
            name = "GitHub",
            badgeText = "GH",
            badgeColorHex = "#24292F",
            category = BotConnectorCategory.DEV_DESIGN,
            summary = "管理仓库 Issue、PR 代码评审与 Actions 状态",
            secretEnvKey = "GITHUB_PERSONAL_ACCESS_TOKEN",
            tokenLabel = "GitHub PAT (ghp_... / github_pat_...)",
            defaultMcpUrl = "https://api.githubcopilot.com/mcp/",
            webLoginUrl = "https://github.com/login",
        ),
        BotConnectorSpec(
            id = "conn_linear",
            name = "Linear",
            badgeText = "LN",
            badgeColorHex = "#5E6AD2",
            category = BotConnectorCategory.DEV_DESIGN,
            summary = "同步研发迭代 Issue、路线图与缺陷跟踪",
            secretEnvKey = "LINEAR_API_KEY",
            defaultMcpUrl = "https://mcp.linear.app/sse",
            webLoginUrl = "https://linear.app",
        ),
        BotConnectorSpec(
            id = "conn_figma",
            name = "Figma",
            badgeText = "Fg",
            badgeColorHex = "#EC4899",
            category = BotConnectorCategory.DEV_DESIGN,
            summary = "读取设计稿节点规范、组件 Token 与视觉批注",
            secretEnvKey = "FIGMA_ACCESS_TOKEN",
            webLoginUrl = "https://www.figma.com",
        ),
        // 国内常用网页登录态
        BotConnectorSpec(
            id = "web_xiaohongshu",
            name = "小红书网页版",
            badgeText = "红",
            badgeColorHex = "#EF4444",
            category = BotConnectorCategory.WEB_SESSION,
            summary = "内置浏览器扫码/登录后，Bot 可携带登录态检索笔记与评论",
            webLoginUrl = "https://www.xiaohongshu.com",
        ),
        BotConnectorSpec(
            id = "web_zhihu",
            name = "知乎",
            badgeText = "知",
            badgeColorHex = "#0284C7",
            category = BotConnectorCategory.WEB_SESSION,
            summary = "登录后支持读取深度问答、专栏文章与热榜讨论",
            webLoginUrl = "https://www.zhihu.com",
        ),
        BotConnectorSpec(
            id = "web_bilibili",
            name = "哔哩哔哩",
            badgeText = "B",
            badgeColorHex = "#FB7299",
            category = BotConnectorCategory.WEB_SESSION,
            summary = "保持网页登录态以查看专栏、字幕与UP主动态",
            webLoginUrl = "https://www.bilibili.com",
        ),
    )

    fun hasWebCookie(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return runCatching {
            val raw = CookieManager.getInstance().getCookie(url).orEmpty().trim()
            raw.length > 12 && raw.contains('=')
        }.getOrDefault(false)
    }

    /** 仅过期并清除指定站点 URL 下的 Cookie，不影响其他已登录站点。 */
    fun clearSiteCookies(url: String?) {
        if (url.isNullOrBlank()) return
        runCatching {
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie(url).orEmpty()
            raw.split(';').forEach { pair ->
                val name = pair.substringBefore('=').trim()
                if (name.isNotEmpty()) {
                    cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                }
            }
            cm.flush()
        }
    }
}
