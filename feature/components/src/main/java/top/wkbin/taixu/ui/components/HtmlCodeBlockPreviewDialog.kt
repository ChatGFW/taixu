package top.wkbin.taixu.ui.components

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.wkbin.taixu.ui.miuix.TextButton
import top.yukonga.miuix.kmp.basic.Text

/** 由聊天容器注入，用于将预览沙箱捕获到的 JS 错误回传到输入框让 AI 修复。 */
val LocalHtmlPreviewFixCallback =
    staticCompositionLocalOf<((code: String, language: String, errorLog: String) -> Unit)?> { null }

internal fun wrapPreviewDocument(code: String, language: String): String {
    val normalizedLang = language.trim().lowercase()
    val errorBridge = """
        <script>
        (function() {
          window.addEventListener('error', function(e) {
            console.error('[TaiXuPreview] ' + (e.message || 'Runtime error') + (e.lineno ? ' (line ' + e.lineno + ')' : ''));
          });
          window.addEventListener('unhandledrejection', function(e) {
            var reason = e && e.reason ? (e.reason.message || String(e.reason)) : 'Unhandled rejection';
            console.error('[TaiXuPreview] ' + reason);
          });
        })();
        </script>
    """.trimIndent()
    if (normalizedLang == "svg") {
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1.0" />
              <style>html,body{margin:0;padding:12px;display:flex;align-items:center;justify-content:center;min-height:100vh;box-sizing:border-box;background:#fafafa;}svg{max-width:100%;height:auto;}</style>
              $errorBridge
            </head>
            <body>$code</body>
            </html>
        """.trimIndent()
    }
    val lower = code.lowercase()
    return when {
        "<head>" in lower -> {
            val idx = lower.indexOf("<head>") + "<head>".length
            code.substring(0, idx) + "\n$errorBridge\n" + code.substring(idx)
        }
        "<html" in lower -> {
            val idx = lower.indexOf('>', startIndex = lower.indexOf("<html"))
            if (idx >= 0) code.substring(0, idx + 1) + "\n$errorBridge\n" + code.substring(idx + 1) else "$errorBridge\n$code"
        }
        else -> """
            <!doctype html>
            <html>
            <head><meta charset="utf-8" /><meta name="viewport" content="width=device-width,initial-scale=1.0" />$errorBridge</head>
            <body>$code</body>
            </html>
        """.trimIndent()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HtmlCodeBlockPreviewDialog(
    code: String,
    language: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = RuntimeTheme.colorScheme
    val fixCallback = LocalHtmlPreviewFixCallback.current
    val capturedErrors = remember(code, language) { mutableStateListOf<String>() }
    var reloadKey by remember { mutableIntStateOf(0) }
    val wrappedHtml = remember(code, language) { wrapPreviewDocument(code, language) }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        val msg = consoleMessage.message().orEmpty().trim()
                        if (msg.isNotEmpty() && msg !in capturedErrors && capturedErrors.size < 8) {
                            capturedErrors += msg
                        }
                    }
                    return super.onConsoleMessage(consoleMessage)
                }
            }
        }
    }

    DisposableEffect(webView) {
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (language.trim().equals("svg", ignoreCase = true)) "SVG 沙箱预览" else "HTML 小应用沙箱预览",
                        style = RuntimeTheme.typography.titleMedium,
                        color = colors.onSurface,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            capturedErrors.clear()
                            reloadKey++
                        }) { Text("刷新") }
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }
                }

                AndroidView(
                    factory = { webView },
                    update = { view ->
                        view.tag = reloadKey
                        view.loadDataWithBaseURL(
                            "https://taixu-preview.invalid/",
                            wrappedHtml,
                            "text/html",
                            "UTF-8",
                            null,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )

                if (capturedErrors.isNotEmpty()) {
                    val errorSummary = capturedErrors.joinToString("\n")
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        shape = RuntimeTheme.shapes.small,
                        color = colors.errorContainer,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = capturedErrors.first(),
                                style = RuntimeTheme.typography.bodySmall,
                                color = colors.onErrorContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("taixu_preview_error", errorSummary))
                                }) {
                                    Text("复制报错", color = colors.onErrorContainer)
                                }
                                if (fixCallback != null) {
                                    RuntimeButton(onClick = {
                                        fixCallback(code, language, errorSummary)
                                        onDismiss()
                                    }) {
                                        Text("让 AI 修复")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
