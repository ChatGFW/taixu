package top.wkbin.taixu.harness.remote

import java.net.URI
import java.net.URLDecoder

/**
 * 手机端 OAuth 2.1 授权页 HTML 渲染器（中/英双语 + 暗色模式 + `no-referrer`）与表单/重定向辅助。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
internal object RemoteOAuthHtml {
    val AUTH_SECURITY_HEADERS: Map<String, String> = mapOf(
        "X-Frame-Options" to "DENY",
        "Content-Security-Policy" to "frame-ancestors 'none'; default-src 'none'; style-src 'unsafe-inline'; form-action 'self'",
        "Cache-Control" to "no-store",
        "Referrer-Policy" to "no-referrer",
    )

    fun isValidRedirect(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.fragment != null || uri.host.isNullOrEmpty() || uri.userInfo != null) return false
        return uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1"))
    }

    fun parseForm(raw: String): Map<String, String> =
        raw.split('&').filter { it.isNotEmpty() }.mapNotNull { part ->
            val eq = part.indexOf('=')
            runCatching {
                val key = URLDecoder.decode(if (eq < 0) part else part.substring(0, eq), "UTF-8")
                val value = if (eq < 0) "" else URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                key to value
            }.getOrNull()
        }.toMap()

    fun extractCookie(cookieHeader: String?, name: String): String? =
        cookieHeader.orEmpty().split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() }

    fun sameOrigin(originHeader: String?, issuerBase: String): Boolean {
        val o = runCatching { URI(originHeader?.trim().orEmpty()) }.getOrNull() ?: return false
        val b = runCatching { URI(issuerBase.trim()) }.getOrNull() ?: return false
        val oScheme = o.scheme?.lowercase() ?: return false
        val bScheme = b.scheme?.lowercase() ?: return false
        val oHost = o.host?.lowercase() ?: return false
        val bHost = b.host?.lowercase() ?: return false
        fun effPort(u: URI, s: String) = if (u.port != -1) u.port else if (s == "https") 443 else 80
        return oScheme == bScheme && oHost == bHost && effPort(o, oScheme) == effPort(b, bScheme)
    }

    fun isChinese(acceptLanguage: String?): Boolean =
        acceptLanguage.orEmpty().split(',').firstOrNull()?.trim()?.lowercase()?.startsWith("zh") == true

    fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    fun renderErrorPage(zh: Boolean, problemCode: String?): String {
        val title = if (zh) "无法授权" else "Can’t authorize"
        val msg = when (problemCode) {
            "unknown_client" -> if (zh) "该客户端登记已失效，请返回重新发起连接。" else "This client’s registration has expired. Go back and connect again."
            "bad_redirect" -> if (zh) "回调地址与登记不一致，已拒绝。" else "The return address does not match the registered redirect URI."
            "bad_csrf" -> if (zh) "授权页面已过期，请刷新后重试。" else "This authorization form expired. Reload and try again."
            else -> if (zh) "授权请求不完整，请返回重新发起连接。" else "The authorization request is incomplete. Go back and connect again."
        }
        return wrap(if (zh) "zh" else "en", title, "<div class=\"brand\">${if (zh) "太墟 TaiXu" else "TaiXu"}</div><h1>${escapeHtml(title)}</h1><p class=\"who\">${escapeHtml(msg)}</p>")
    }

    fun renderConsentPage(
        zh: Boolean,
        clientName: String,
        redirectHost: String,
        hiddenFields: List<Pair<String, String>>,
        authorizePath: String,
        error: String?,
        locked: Boolean,
    ): String {
        val title = if (zh) "允许「$clientName」访问太墟？" else "Allow “$clientName” to access TaiXu?"
        val returnsText = if (zh) {
            "授权后将返回 <b>${escapeHtml(redirectHost)}</b>。若不认识该站点请点击拒绝。"
        } else {
            "You’ll return to <b>${escapeHtml(redirectHost)}</b>. If you don’t recognize this site, choose Deny."
        }
        val abilities = if (zh) {
            listOf(
                "通过 MCP 调用太墟当前已开放的工具能力",
                "仅限于本机手机端显式授权的客户端访问",
                "敏感操作仍遵循太墟本地审批策略",
            )
        } else {
            listOf(
                "Invoke MCP tools currently exposed by TaiXu on your phone",
                "Access is restricted to explicitly authorized clients",
                "Sensitive actions remain governed by local approval policies",
            )
        }
        val codeLabel = if (zh) "授权码" else "Authorization code"
        val codeHelp = if (zh) "请在手机太墟「设置 › 远程接入」查看当前 6 位授权码。" else "Find the current 6-digit code in TaiXu Settings › Remote Access."
        val errText = when {
            locked -> if (zh) "连续输入错误过多，请 1 分钟后再试。" else "Too many wrong codes. Wait a minute and try again."
            error != null -> if (zh) "授权码不正确，请核对手机上显示的数字。" else "Incorrect code. Check the digits currently shown on your phone."
            else -> null
        }
        val allowText = if (zh) "允许" else "Allow"
        val denyText = if (zh) "拒绝" else "Deny"

        val body = buildString {
            append("<div class=\"brand\">").append(if (zh) "太墟 TaiXu" else "TaiXu").append("</div>")
            append("<h1>").append(escapeHtml(title)).append("</h1>")
            append("<p class=\"who\">").append(returnsText).append("</p>")
            if (error == null) {
                append("<div class=\"card\">")
                abilities.forEach { append("<p>").append(escapeHtml(it)).append("</p>") }
                append("</div>")
            }
            append("<form method=\"post\" action=\"").append(escapeHtml(authorizePath)).append("\">")
            hiddenFields.forEach { (k, v) ->
                append("<input type=\"hidden\" name=\"").append(escapeHtml(k))
                    .append("\" value=\"").append(escapeHtml(v)).append("\">")
            }
            append("<label class=\"field").append(if (error != null || locked) " err" else "").append("\">")
            append("<span>").append(escapeHtml(codeLabel)).append("</span>")
            append("<input name=\"code\" inputmode=\"numeric\" autocomplete=\"one-time-code\" maxlength=\"7\" placeholder=\"000000\" autofocus>")
            append("</label>")
            errText?.let { append("<p class=\"ferr\">").append(escapeHtml(it)).append("</p>") }
            append("<p class=\"help\">").append(escapeHtml(codeHelp)).append("</p>")
            append("<div class=\"btns\">")
            append("<button name=\"action\" value=\"deny\" class=\"t\">").append(escapeHtml(denyText)).append("</button>")
            append("<button name=\"action\" value=\"allow\">").append(escapeHtml(allowText)).append("</button>")
            append("</div></form>")
        }
        return wrap(if (zh) "zh" else "en", title, body)
    }

    private fun wrap(lang: String, title: String, body: String): String =
        "<!DOCTYPE html><html lang=\"$lang\"><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<meta name=\"referrer\" content=\"no-referrer\">" +
            "<title>${escapeHtml(title)}</title><style>$STYLE</style></head>" +
            "<body><main>$body</main></body></html>"

    private const val STYLE =
        "*{box-sizing:border-box;margin:0;padding:0}" +
            "body{font-family:-apple-system,'PingFang SC','Noto Sans SC',Roboto,sans-serif;background:#F2F2F5;color:#1C1C1E;line-height:1.5}" +
            "main{max-width:420px;margin:0 auto;padding:40px 22px}" +
            ".brand{font-size:13px;color:#8A8B93;margin-bottom:18px}" +
            "h1{font-size:20px;font-weight:600;line-height:1.4;margin-bottom:6px}" +
            ".who{font-size:13px;color:#8A8B93;margin-bottom:18px}" +
            ".card{background:#fff;border-radius:16px;padding:6px 16px;margin-bottom:16px}" +
            ".card p{font-size:14px;padding:8px 0}.card p+p{border-top:.5px solid rgba(0,0,0,.08)}" +
            ".field{display:block;background:#fff;border-radius:14px;padding:12px 16px;margin-bottom:6px}" +
            ".field span{display:block;font-size:12px;color:#8A8B93;margin-bottom:4px}" +
            ".field input{border:0;outline:0;width:100%;font-size:24px;letter-spacing:8px;font-variant-numeric:tabular-nums;background:transparent;color:inherit}" +
            ".field.err{box-shadow:inset 0 0 0 1.5px #D93636}" +
            ".ferr{font-size:12px;color:#D93636;margin:0 4px 6px}" +
            ".help{font-size:12px;color:#8A8B93;margin:0 4px 18px}" +
            ".btns{display:flex;gap:10px}" +
            "button{flex:1;height:44px;border:0;border-radius:22px;background:#1C1C1E;color:#fff;font-size:15px;font-family:inherit;cursor:pointer}" +
            "button.t{background:#E6E6EA;color:#1C1C1E}" +
            "@media (prefers-color-scheme:dark){body{background:#000;color:#F2F2F5}.card,.field{background:#1C1C1E}" +
            ".card p+p{border-top-color:rgba(255,255,255,.1)}button{background:#F2F2F5;color:#1C1C1E}button.t{background:#2C2C2E;color:#F2F2F5}}"
}
