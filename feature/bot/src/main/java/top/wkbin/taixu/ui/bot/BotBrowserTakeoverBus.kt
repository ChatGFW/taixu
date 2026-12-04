package top.wkbin.taixu.ui.bot

import android.webkit.CookieManager
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import top.wkbin.taixu.core.browser.BrowserHelpRequests
import top.wkbin.taixu.core.browser.BrowserHumanControl
import top.wkbin.taixu.runtime.browser.BrowserRegistry

@Immutable
data class BrowserTakeoverUiState(
    val humanInControl: Boolean = false,
    val helpRequested: Boolean = false,
    val lastRefusedTool: String? = null,
    val helpDetail: String? = null,
    val activeUrl: String = "https://www.bing.com",
    val activeTitle: String = "",
    val cookieVersion: Int = 0,
)

/**
 * 衔接 [BrowserHumanControl]、[BrowserHelpRequests] 与 Bot 聊天 / 2.5D 赛博工作室的人工接管状态桥：
 * - 当 Bot 在网页遇到人工接管闸门或发起求助时，实时向私聊、群聊与赛博工作室推送接管提示；
 * - 支持用户在任意聊天内一键拉起内置 WebView 登录授权 / 过二次验证 / 手动确认，完成后一键交还控制权给 Bot。
 */
class BotBrowserTakeoverBus(
    private val browserRegistry: BrowserRegistry? = null,
) {
    private val _state = MutableStateFlow(
        BrowserTakeoverUiState(humanInControl = BrowserHumanControl.humanHasControl()),
    )
    val state: StateFlow<BrowserTakeoverUiState> = _state.asStateFlow()

    private val controlListener = BrowserHumanControl.CoBrowsingListener { coBrowsingEnabled ->
        _state.update {
            it.copy(
                humanInControl = !coBrowsingEnabled,
                helpRequested = if (coBrowsingEnabled) false else it.helpRequested,
            )
        }
    }

    private val helpListener = BrowserHelpRequests.Listener { toolName, detail ->
        val liveUrl = resolveEngineUrl() ?: _state.value.activeUrl
        _state.update {
            it.copy(
                humanInControl = BrowserHumanControl.humanHasControl(),
                helpRequested = true,
                lastRefusedTool = toolName,
                helpDetail = detail,
                activeUrl = liveUrl,
            )
        }
    }

    init {
        BrowserHumanControl.addListener(controlListener)
        BrowserHelpRequests.addListener(helpListener)
    }

    fun requestHumanTakeover(targetUrl: String? = null, reason: String? = null) {
        val nextUrl = targetUrl?.takeIf { it.isNotBlank() } ?: resolveEngineUrl() ?: _state.value.activeUrl
        BrowserHumanControl.setCoBrowsingEnabled(false)
        _state.update {
            it.copy(
                humanInControl = true,
                helpRequested = reason != null || it.helpRequested,
                helpDetail = reason ?: it.helpDetail,
                activeUrl = nextUrl,
            )
        }
    }

    fun releaseControlToBot() {
        runCatching { CookieManager.getInstance().flush() }
        BrowserHumanControl.setCoBrowsingEnabled(true)
        _state.update {
            it.copy(
                humanInControl = false,
                helpRequested = false,
                lastRefusedTool = null,
                helpDetail = null,
                cookieVersion = it.cookieVersion + 1,
            )
        }
    }

    fun onPageVisited(url: String, title: String = "") {
        if (url.isBlank()) return
        runCatching { CookieManager.getInstance().flush() }
        _state.update {
            it.copy(
                activeUrl = url,
                activeTitle = title,
                cookieVersion = it.cookieVersion + 1,
            )
        }
    }

    fun bumpCookieVersion() {
        runCatching { CookieManager.getInstance().flush() }
        _state.update { it.copy(cookieVersion = it.cookieVersion + 1) }
    }

    fun dismissHelpBanner() {
        _state.update { it.copy(helpRequested = false) }
    }

    private fun resolveEngineUrl(): String? = runCatching {
        val engine = browserRegistry?.getDefault() ?: return null
        val tab = engine.activeTab() ?: return null
        engine.eventBus.urlOf(tab.tabId)?.takeIf { it.isNotBlank() } ?: tab.url.takeIf { it.isNotBlank() }
    }.getOrNull()
}
