package top.wkbin.taixu.harness.remote

import java.security.MessageDigest
import top.wkbin.taixu.core.browser.ActionPolicyInitiator
import top.wkbin.taixu.harness.mcp.server.McpAuthFilter

/** 与传输层（Relay WSS / Tailscale Funnel / Ktor）解耦的 HTTP 请求模型。 */
data class RemoteHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    val query: String = "",
    val source: String = "remote",
) {
    /** 大小写无关地读取请求头。 */
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** 与传输层解耦的 HTTP 响应模型。 */
data class RemoteHttpResponse(
    val status: Int,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    companion object {
        fun json(
            status: Int,
            payload: String,
            extraHeaders: Map<String, String> = emptyMap(),
        ): RemoteHttpResponse = RemoteHttpResponse(
            status = status,
            body = payload.toByteArray(Charsets.UTF_8),
            headers = mapOf("Content-Type" to "application/json; charset=utf-8") + extraHeaders,
        )

        fun html(
            status: Int,
            page: String,
            extraHeaders: Map<String, String> = emptyMap(),
        ): RemoteHttpResponse = RemoteHttpResponse(
            status = status,
            body = page.toByteArray(Charsets.UTF_8),
            headers = mapOf("Content-Type" to "text/html; charset=utf-8") + extraHeaders,
        )

        fun empty(status: Int, headers: Map<String, String> = emptyMap()): RemoteHttpResponse =
            RemoteHttpResponse(status = status, body = ByteArray(0), headers = headers)
    }
}

/** 远程接入通用常量时间比较工具。 */
object RemoteCrypto {
    fun constantTimeEquals(a: String, b: String): Boolean = MessageDigest.isEqual(
        a.toByteArray(Charsets.UTF_8),
        b.toByteArray(Charsets.UTF_8),
    )
}

/**
 * 远程公网入口统一路由器：所有来自 Relay WSS 与 Tailscale Funnel 的请求
 * 均先经过 OAuth 端点或统一 Bearer 鉴权，再分发至 [mcpHandler]。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class RemoteGatewayRouter(
    private val oauth: RemoteOAuthServer?,
    private val staticTokenProvider: () -> String?,
    private val mcpHandler: suspend (body: String, initiatorKind: String) -> String?,
) {
    suspend fun route(req: RemoteHttpRequest): RemoteHttpResponse {
        if (req.body.size > MAX_MCP_BODY_BYTES) {
            return RemoteHttpResponse.json(413, """{"error":"request_too_large"}""")
        }
        oauth?.handle(req)?.let { return it }

        val authHeader = req.header("Authorization")
        val bearerToken = authHeader
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val authorized = McpAuthFilter.isAcceptable(authHeader, staticTokenProvider()) ||
            (bearerToken != null && oauth?.accepts(bearerToken) == true)
        if (!authorized) {
            return RemoteHttpResponse.json(
                status = 401,
                payload = """{"error":"unauthorized"}""",
                extraHeaders = mapOf("WWW-Authenticate" to (oauth?.challenge() ?: "Bearer")),
            )
        }

        if (req.path != "/mcp") {
            return RemoteHttpResponse.json(404, """{"error":"not_found"}""")
        }
        if (!req.method.equals("POST", ignoreCase = true)) {
            return RemoteHttpResponse.json(
                status = 405,
                payload = """{"error":"method_not_allowed"}""",
                extraHeaders = mapOf("Allow" to "POST"),
            )
        }
        if (req.body.size > MAX_MCP_BODY_BYTES) {
            return RemoteHttpResponse.json(413, """{"error":"request_too_large"}""")
        }
        // 远程入口统一降级为 `handoff`，绝不信任客户端自报的 person/system/workflow/schedule。
        val initiator = ActionPolicyInitiator.HANDOFF
        val payload = mcpHandler(req.body.toString(Charsets.UTF_8), initiator)
            ?: return RemoteHttpResponse.empty(202)
        return RemoteHttpResponse.json(200, payload)
    }

    companion object {
        const val MAX_MCP_BODY_BYTES: Int = 1_048_576
    }
}
