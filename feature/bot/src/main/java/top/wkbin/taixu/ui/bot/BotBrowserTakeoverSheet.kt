package top.wkbin.taixu.ui.bot

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import top.wkbin.taixu.harness.bot.BotCookieSlotManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeLinearProgressIndicator
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun BrowserTakeoverBanner(
    state: BrowserTakeoverUiState,
    onOpenTakeover: () -> Unit,
    onReleaseQuick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.helpRequested && !state.humanInControl) return
    val sem = semanticColors()
    val isUrgent = state.helpRequested

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .squircleSurface(
                if (isUrgent) sem.warning.copy(alpha = 0.15f)
                else RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f),
                cornerRadius = 13.dp,
            )
            .clickable(onClick = onOpenTakeover)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RuntimeIcon(
            if (isUrgent) RuntimeIconName.Alert else RuntimeIconName.Globe,
            Modifier.size(18.dp),
            tint = if (isUrgent) sem.warning else RuntimeTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = if (isUrgent) "🖐️ Bot 请求人工接管浏览器" else "🖐️ 人工接管浏览器中",
                style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    if (!state.helpDetail.isNullOrBlank() && state.lastRefusedTool == "browser.request_takeover") {
                        append(state.helpDetail)
                    } else {
                        state.lastRefusedTool?.let { append("已拦截 $it · ") }
                        append("点此打开网页处理，完成后交还控制权")
                    }
                },
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BotCompactPill(
            text = if (isUrgent) "接手" else "交还",
            primary = isUrgent,
            onClick = if (isUrgent) onOpenTakeover else onReleaseQuick,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BotBrowserTakeoverSheet(
    initialUrl: String,
    takeoverBus: BotBrowserTakeoverBus,
    state: BrowserTakeoverUiState,
    onDismiss: () -> Unit,
    targetBotId: String? = null,
    cookieSlotManager: BotCookieSlotManager? = null,
    onOAuthCallback: ((Uri) -> Unit)? = null,
    onHandbackAndResume: ((visitedUrl: String) -> Unit)? = null,
) {
    var urlInput by rememberSaveable(initialUrl) { mutableStateOf(initialUrl.ifBlank { "https://www.bing.com" }) }
    var currentUrl by remember { mutableStateOf(urlInput) }
    var pageTitle by remember { mutableStateOf("") }
    var loadProgress by remember { mutableIntStateOf(100) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var cookieTick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val emptyIds = remember { MutableStateFlow(emptySet<String>()) }
    val isolatedBotIds by (cookieSlotManager?.isolatedBotIds ?: emptyIds).collectAsStateWithLifecycle()
    val isSlotIsolated = targetBotId != null && targetBotId in isolatedBotIds
    val webHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.50f).coerceIn(260.dp, 440.dp)

    LaunchedEffect(targetBotId, initialUrl, isSlotIsolated) {
        cookieSlotManager?.enterUiTakeover(targetBotId, initialUrl)
        cookieTick++
    }

    val closeAndRestore: () -> Unit = {
        scope.launch {
            cookieSlotManager?.exitUiTakeover()
            onDismiss()
        }
    }

    DisposableEffect(Unit) {
        takeoverBus.requestHumanTakeover(urlInput)
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            webViewRef?.stopLoading()
            webViewRef?.destroy()
        }
    }

    ModalBottomSheet(
        onDismissRequest = closeAndRestore,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        title = pageTitle.take(24).ifBlank { "网页授权与人工接管" },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusBadge(if (state.humanInControl) "🖐️ 人工接管中" else "🤖 共浏览开启")
                    if (remember(currentUrl, cookieTick) { BotConnectorCatalog.hasWebCookie(currentUrl) }) {
                        StatusBadge("🟢 已登录")
                    }
                    if (targetBotId != null && cookieSlotManager != null) {
                        BotCompactPill(
                            text = if (isSlotIsolated) "🔒 独立槽位" else "🌐 共享槽位",
                            primary = isSlotIsolated,
                            onClick = {
                                scope.launch {
                                    cookieSlotManager.setBotIsolated(targetBotId, !isSlotIsolated)
                                    cookieSlotManager.enterUiTakeover(targetBotId, currentUrl)
                                    cookieTick++
                                    webViewRef?.reload()
                                }
                            },
                        )
                    }
                }
                RuntimeIconButton(
                    onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() },
                    modifier = Modifier.size(34.dp),
                    contentDescription = "后退",
                ) {
                    RuntimeIcon(RuntimeIconName.Back, Modifier.size(17.dp))
                }
                RuntimeIconButton(
                    onClick = { webViewRef?.reload() },
                    modifier = Modifier.size(34.dp),
                    contentDescription = "刷新",
                ) {
                    RuntimeIcon(RuntimeIconName.Refresh, Modifier.size(17.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuntimeFilledTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("输入网址…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                BotCompactPill(
                    text = "前往",
                    primary = true,
                    onClick = {
                        val normalized = normalizeWebUrl(urlInput)
                        urlInput = normalized
                        webViewRef?.loadUrl(normalized)
                    },
                )
            }

            if (loadProgress in 1..99) {
                RuntimeLinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(webHeight)
                    .squircleClip(12.dp),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(webHeight),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    pageTitle = title.orEmpty()
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val target = request?.url ?: return false
                                    if (target.scheme == "taixu" && target.host == "oauth") {
                                        onOAuthCallback?.invoke(target)
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    val finalUrl = url.orEmpty()
                                    if (finalUrl.isNotBlank()) {
                                        currentUrl = finalUrl
                                        urlInput = finalUrl
                                        cookieTick++
                                        takeoverBus.onPageVisited(finalUrl, view?.title.orEmpty())
                                        scope.launch { cookieSlotManager?.recordUiPageVisited(finalUrl) }
                                    }
                                }
                            }
                            loadUrl(normalizeWebUrl(initialUrl))
                            webViewRef = this
                        }
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BotSheetActionButton(
                    text = "暂不交还",
                    primary = false,
                    onClick = {
                        takeoverBus.bumpCookieVersion()
                        closeAndRestore()
                    },
                    modifier = Modifier.weight(0.38f),
                )
                BotSheetActionButton(
                    text = if (onHandbackAndResume != null) "完成并交还 Bot" else "完成授权",
                    leadingIcon = RuntimeIconName.Check,
                    primary = true,
                    onClick = {
                        scope.launch {
                            cookieSlotManager?.exitUiTakeover()
                            takeoverBus.releaseControlToBot()
                            onHandbackAndResume?.invoke(currentUrl)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(0.62f),
                )
            }
        }
    }
}

private fun normalizeWebUrl(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return "https://www.bing.com"
    return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "https://$clean"
}
