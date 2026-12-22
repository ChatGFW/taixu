package top.wkbin.taixu.harness.remote

import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

enum class RelayConnectionState { OFF, CONNECTING, ONLINE, OFFLINE, UNAUTHORIZED, INCOMPATIBLE }

@Serializable
internal data class RelayFrame(
    val type: String,
    val id: String,
    val method: String = "",
    val path: String = "",
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
    val status: Int = 0,
    val query: String = "",
    val client: String = "",
)

/**
 * 出站 WSS 反向隧道客户端：连接自建 Go Relay 网关接收外部 MCP / OAuth 请求。
 * 支持指数退避重连、网络切换快速重建，永不重放已收到的业务请求；单连接并发上限 8。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class RelayTunnelClient(
    private val scope: CoroutineScope,
    private val handle: suspend (RemoteHttpRequest) -> RemoteHttpResponse,
    private val http: OkHttpClient = defaultWsClient(),
    private val allowLoopbackHttp: Boolean = false,
    private val reconnectDelay: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutableState = MutableStateFlow(RelayConnectionState.OFF)
    val state: StateFlow<RelayConnectionState> = mutableState.asStateFlow()

    private var loopJob: Job? = null
    private var currentSession: Session? = null
    private var identityKey: String? = null
    private val networkSignals = Channel<Unit>(Channel.CONFLATED)

    @Synchronized
    fun networkChanged() {
        if (identityKey == null) return
        currentSession?.dispose(forceCancel = true)
        networkSignals.trySend(Unit)
    }

    @Synchronized
    fun start(pairing: RelayPairing) {
        val key = "${pairing.gateway}\n${pairing.deviceToken}"
        if (loopJob?.isActive == true && identityKey == key) return
        stop()
        val url = RelayGatewayApi.parseOrigin(pairing.gateway, allowLoopbackHttp).newBuilder()
            .encodedPath("/device").build()
        identityKey = key
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${pairing.deviceToken}")
            .header("Sec-WebSocket-Protocol", SUPPORTED_PROTOCOLS.joinToString(", "))
            .build()
        loopJob = scope.launch {
            var attempts = 0
            while (true) {
                val session = Session(this)
                synchronized(this@RelayTunnelClient) {
                    if (identityKey != key) return@launch
                    currentSession = session
                    mutableState.value = RelayConnectionState.CONNECTING
                }
                val ws = http.newWebSocket(request, session)
                val cancelledDuringCreate = synchronized(this@RelayTunnelClient) {
                    if (identityKey != key || currentSession !== session) true
                    else { session.socket = ws; false }
                }
                if (cancelledDuringCreate) {
                    ws.cancel()
                    session.dispose(forceCancel = true)
                    return@launch
                }
                val terminalAuthFailure = try {
                    session.finished.await()
                } finally {
                    session.dispose()
                }
                synchronized(this@RelayTunnelClient) {
                    if (identityKey != key) return@launch
                    currentSession = null
                    mutableState.value = when {
                        session.incompatible -> RelayConnectionState.INCOMPATIBLE
                        terminalAuthFailure -> RelayConnectionState.UNAUTHORIZED
                        else -> RelayConnectionState.OFFLINE
                    }
                }
                if (terminalAuthFailure) return@launch
                val healthyDuration = session.opened && (System.currentTimeMillis() - session.openedAtMs) >= MIN_HEALTHY_CONN_MS
                attempts = if (healthyDuration) 0 else (attempts + 1).coerceAtMost(6)
                val waitMs = (1_000L shl attempts).coerceAtMost(60_000L) + Random.nextLong(500L)
                coroutineScope {
                    val waiter = async { reconnectDelay(waitMs) }
                    try {
                        select {
                            waiter.onAwait {}
                            networkSignals.onReceive {}
                        }
                    } finally {
                        waiter.cancel()
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        identityKey = null
        loopJob?.cancel()
        loopJob = null
        currentSession?.dispose(forceCancel = true)
        currentSession = null
        mutableState.value = RelayConnectionState.OFF
        while (networkSignals.tryReceive().isSuccess) { /* 清理过期网络事件 */ }
    }

    private inner class Session(parent: CoroutineScope) : WebSocketListener() {
        val finished = CompletableDeferred<Boolean>()
        val workers = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
        var socket: WebSocket? = null
        @Volatile var opened = false
        @Volatile var openedAtMs = 0L
        @Volatile var incompatible = false
        @Volatile private var closingGracefully = false
        @Volatile private var draining = false
        private val activeJobs = LinkedHashMap<String, Job>()
        private val seenIds = HashSet<String>()

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (response.header("Sec-WebSocket-Protocol") !in SUPPORTED_PROTOCOLS) {
                incompatible = true
                webSocket.cancel()
                finished.complete(true)
                return
            }
            synchronized(this@RelayTunnelClient) {
                if (currentSession !== this) {
                    webSocket.cancel()
                    return
                }
                opened = true
                openedAtMs = System.currentTimeMillis()
                mutableState.value = RelayConnectionState.ONLINE
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closingGracefully) return
            if (text.length > MAX_FRAME || text.toByteArray(Charsets.UTF_8).size > MAX_FRAME) {
                reject(webSocket); return
            }
            val frame = runCatching { json.decodeFromString(RelayFrame.serializer(), text) }.getOrNull()
            if (frame == null || !FRAME_ID.matches(frame.id)) {
                reject(webSocket); return
            }
            if (frame.type == "cancel") {
                synchronized(activeJobs) { activeJobs[frame.id]?.cancel() }
                return
            }
            val bodyBytes = runCatching { Base64.getDecoder().decode(frame.body) }.getOrNull()
            val normalizedHeaders = frame.headers.mapKeys { it.key.lowercase() }
            if (frame.type != "request" || frame.method !in ALLOWED_METHODS || !isAllowedPath(frame.path) ||
                frame.status != 0 || frame.query.length > 8192 || frame.query.any { it == '#' || it == '\r' || it == '\n' } ||
                !CLIENT_ID.matches(frame.client) || bodyBytes == null || bodyBytes.size > MAX_BODY ||
                !areValidHeaders(normalizedHeaders)
            ) {
                reject(webSocket); return
            }
            synchronized(activeJobs) {
                if (!seenIds.add(frame.id)) {
                    reject(webSocket); return
                }
                if (draining) {
                    sendResponse(webSocket, frame.id, RemoteHttpResponse.json(503, """{"error":"reconnecting"}"""))
                    return
                }
                if (seenIds.size > 4096) {
                    draining = true
                    val inFlight = activeJobs.values.toList()
                    workers.launch {
                        inFlight.forEach { runCatching { it.join() } }
                        closingGracefully = true
                        webSocket.close(1001, "Reconnect")
                        finished.complete(false)
                    }
                    sendResponse(webSocket, frame.id, RemoteHttpResponse.json(503, """{"error":"reconnecting"}"""))
                    return
                }
                if (activeJobs.size >= MAX_CONCURRENT) {
                    sendResponse(webSocket, frame.id, RemoteHttpResponse.json(429, """{"error":"device_busy"}"""))
                    return
                }
                val job = workers.launch(start = CoroutineStart.LAZY) {
                    try {
                        val req = RemoteHttpRequest(
                            method = frame.method,
                            path = frame.path,
                            headers = normalizedHeaders,
                            body = bodyBytes,
                            query = frame.query,
                            source = "relay|${frame.client}",
                        )
                        sendResponse(webSocket, frame.id, handle(req))
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        sendResponse(webSocket, frame.id, RemoteHttpResponse.json(500, """{"error":"request_failed"}"""))
                    } finally {
                        synchronized(activeJobs) { activeJobs.remove(frame.id) }
                    }
                }
                activeJobs[frame.id] = job
                job.start()
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (closingGracefully) return
            reject(webSocket)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
            finished.complete(code == 1008)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            finished.complete(code == 1008)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            incompatible = response?.code == 426
            finished.complete(incompatible || response?.code in setOf(401, 403))
        }

        private fun reject(ws: WebSocket) {
            closingGracefully = true
            ws.close(1008, "Invalid relay message")
            finished.complete(true)
        }

        private fun sendResponse(ws: WebSocket, id: String, response: RemoteHttpResponse) {
            if (response.body.size > MAX_BODY) {
                sendResponse(ws, id, RemoteHttpResponse.json(502, """{"error":"response_too_large"}"""))
                return
            }
            val safeHeaders = response.headers.mapKeys { it.key.lowercase() }.filterKeys { it in RESPONSE_HEADERS }
            val encoded = json.encodeToString(
                RelayFrame.serializer(),
                RelayFrame(
                    type = "response",
                    id = id,
                    headers = safeHeaders,
                    body = Base64.getEncoder().encodeToString(response.body),
                    status = response.status,
                ),
            )
            if (!ws.send(encoded)) {
                ws.cancel()
                finished.complete(false)
            }
        }

        fun dispose(forceCancel: Boolean = false) {
            workers.cancel()
            if (forceCancel || !closingGracefully) socket?.cancel()
            finished.complete(false)
        }
    }

    companion object {
        const val PROTOCOL_V3 = "taixu-relay.v3"
        const val PROTOCOL_V2 = "taixu-relay.v2"
        val SUPPORTED_PROTOCOLS = setOf(PROTOCOL_V3, PROTOCOL_V2, "mika-relay.v3", "mika-relay.v2")
        const val MAX_BODY = 1_048_576
        private const val MAX_FRAME = 2 * MAX_BODY
        private const val MAX_CONCURRENT = 8
        private const val MIN_HEALTHY_CONN_MS = 15_000L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        private val FRAME_ID = Regex("[A-Za-z0-9_-]{16,64}")
        private val CLIENT_ID = Regex("[0-9A-Fa-f.:/]{0,64}")
        private val ALLOWED_METHODS = setOf("GET", "POST", "DELETE")
        private val REQUEST_HEADERS = setOf(
            "authorization", "origin", "x-taixu-client", "cookie", "sec-fetch-site",
            top.wkbin.taixu.core.browser.ActionPolicyInitiator.HEADER.lowercase(), "content-type",
            "accept", "mcp-protocol-version", "mcp-method", "mcp-name", "mcp-session-id",
            "last-event-id", "accept-language",
        )
        private val RESPONSE_HEADERS = setOf(
            "content-type", "allow", "retry-after", "www-authenticate", "mcp-protocol-version", "location",
            "x-frame-options", "content-security-policy", "cache-control", "referrer-policy", "set-cookie",
        )

        private fun isAllowedPath(path: String): Boolean =
            path == "/mcp" || path == "/api/v1" || path.startsWith("/api/v1/") || RemoteOAuthServer.owns(path)

        private fun areValidHeaders(headers: Map<String, String>): Boolean =
            headers.size <= 16 &&
                headers.entries.sumOf { it.key.length + it.value.length } <= 8192 &&
                headers.all { (k, v) -> k in REQUEST_HEADERS && '\r' !in v && '\n' !in v }

        fun defaultWsClient(): OkHttpClient = RelayGatewayApi.defaultHttpClient().newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
