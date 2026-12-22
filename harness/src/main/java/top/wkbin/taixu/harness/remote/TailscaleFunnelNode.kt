package top.wkbin.taixu.harness.remote

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.EngineConnectorBuilder
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.Writer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Tailscale Funnel 子进程节点状态机。 */
sealed interface TailscaleNodeState {
    data object Off : TailscaleNodeState
    data object Starting : TailscaleNodeState
    data class Login(val url: String) : TailscaleNodeState
    data class Funnel(val url: String, val user: String) : TailscaleNodeState
    data class Ready(val url: String, val user: String) : TailscaleNodeState
    data class Failed(val message: String) : TailscaleNodeState
}

/**
 * 嵌入式 Tailscale Funnel 子进程管理器：
 * 在本机 `127.0.0.1:0` 起 Ktor CIO 回环入口，要求每个转发请求携带启动时生成的随机
 * `X-TaiXu-Tailscale` 密钥（常量时间比对，不符一律 403），并剥离内部头后交由统一 [handler] 鉴权。
 * 子进程通过 stdout NDJSON 上报状态，意外退出时按 2s → 60s 指数退避重启。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class TailscaleFunnelNode(
    private val binary: File,
    private val stateDir: File,
    private val scope: CoroutineScope,
    private val handler: suspend (RemoteHttpRequest) -> RemoteHttpResponse,
    private val onError: (Throwable) -> Unit = {},
    private val hostname: String = "taixu",
) {
    @Serializable
    private data class EventPayload(
        val state: String,
        val url: String = "",
        val user: String = "",
        val message: String = "",
    )

    private val mutableState = MutableStateFlow<TailscaleNodeState>(TailscaleNodeState.Off)
    val state: StateFlow<TailscaleNodeState> = mutableState.asStateFlow()

    private val secret: String = ByteArray(32)
        .also(SecureRandom()::nextBytes)
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private var ingressServer: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var ingressPort: Int = 0
    private var process: Process? = null
    private var stdin: Writer? = null
    private var supervisorJob: Job? = null
    @Volatile private var networkJson: String = "{}"

    init {
        require(HOSTNAME_REGEX.matches(hostname)) { "Invalid Tailscale hostname: $hostname" }
    }

    @Synchronized
    fun start(network: String = "{}") {
        networkJson = network
        if (supervisorJob?.isActive == true) return
        val port = ensureIngressStarted()
        mutableState.value = TailscaleNodeState.Starting
        supervisorJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 2_000L
            while (true) {
                val startedAt = System.currentTimeMillis()
                val exitCode = try {
                    runSubprocessOnce(port)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    onError(e)
                    mutableState.value = TailscaleNodeState.Failed(e.message ?: e::class.simpleName.orEmpty())
                    -1
                }
                if (exitCode == null) return@launch
                if (mutableState.value !is TailscaleNodeState.Failed) {
                    mutableState.value = TailscaleNodeState.Failed("exit $exitCode")
                }
                if (System.currentTimeMillis() - startedAt > 60_000L) backoffMs = 2_000L
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(60_000L)
            }
        }
    }

    @Synchronized
    fun networkChanged(network: String) {
        networkJson = network
        sendCommand(encodeNetCommand(network))
    }

    fun stop() {
        val proc = synchronized(this) {
            supervisorJob?.cancel()
            supervisorJob = null
            runCatching { ingressServer?.stop(100, 300) }
            ingressServer = null
            ingressPort = 0
            process.also {
                process = null
                stdin = null
            }
        }
        proc?.let(::terminateProcess)
        mutableState.value = TailscaleNodeState.Off
    }

    fun logout() {
        val proc = synchronized(this) {
            val current = process
            if (current != null) {
                supervisorJob?.cancel()
                supervisorJob = null
                sendCommand("""{"logout":true}""")
            }
            current
        }
        if (proc != null && !proc.waitFor(20, TimeUnit.SECONDS)) terminateProcess(proc)
        stop()
        stateDir.deleteRecursively()
    }

    /** 回环入口鉴权与内部头剥离（internal 供 JVM 单测直接验证）。 */
    internal suspend fun handleIngress(req: RemoteHttpRequest): RemoteHttpResponse {
        val given = req.header(HEADER_SECRET)
        if (given == null || !RemoteCrypto.constantTimeEquals(given, secret)) {
            return RemoteHttpResponse.empty(403)
        }
        val caller = req.header(HEADER_CALLER)?.takeIf { CALLER_IP.matches(it) } ?: "?"
        val stripped = req.headers.filterKeys {
            !it.equals(HEADER_SECRET, ignoreCase = true) && !it.equals(HEADER_CALLER, ignoreCase = true)
        }
        return handler(req.copy(headers = stripped, source = "tailscale|$caller"))
    }

    internal fun secretForTest(): String = secret

    private fun ensureIngressStarted(): Int {
        ingressServer?.let { if (ingressPort > 0) return ingressPort }
        val exceptionHandler = CoroutineExceptionHandler { _, t -> onError(t) }
        val connector = EngineConnectorBuilder().apply { host = "127.0.0.1"; port = 0 }
        val srv = CoroutineScope(Dispatchers.IO + exceptionHandler).embeddedServer(
            CIO,
            connectors = arrayOf(connector),
            watchPaths = emptyList(),
            parentCoroutineContext = exceptionHandler,
        ) {
            routing {
                route("{...}") {
                    handle {
                        val headerMap = buildMap {
                            call.request.headers.forEach { name, values ->
                                values.firstOrNull()?.let { put(name, it) }
                            }
                        }
                        val givenSecret = headerMap.entries.firstOrNull { it.key.equals(HEADER_SECRET, true) }?.value
                        if (givenSecret == null || !RemoteCrypto.constantTimeEquals(givenSecret, secret)) {
                            call.respondBytes(ByteArray(0), status = HttpStatusCode.Forbidden)
                            return@handle
                        }
                        val contentLength = call.request.headers["Content-Length"]?.toLongOrNull()
                        if (contentLength != null && contentLength > RemoteGatewayRouter.MAX_MCP_BODY_BYTES) {
                            call.respondBytes(ByteArray(0), status = HttpStatusCode.PayloadTooLarge)
                            return@handle
                        }
                        val body = readBoundedBody(call.receiveChannel(), RemoteGatewayRouter.MAX_MCP_BODY_BYTES)
                        if (body == null) {
                            call.respondBytes(ByteArray(0), status = HttpStatusCode.PayloadTooLarge)
                            return@handle
                        }
                        val req = RemoteHttpRequest(
                            method = call.request.httpMethod.value,
                            path = call.request.path(),
                            headers = headerMap,
                            body = body,
                            query = call.request.queryString(),
                            source = "tailscale|?",
                        )
                        val resp = handleIngress(req)
                        var contentType: ContentType? = null
                        resp.headers.forEach { (k, v) ->
                            if (k.equals("Content-Type", ignoreCase = true)) {
                                contentType = runCatching { ContentType.parse(v) }.getOrNull()
                            } else {
                                call.response.header(k, v)
                            }
                        }
                        call.respondBytes(
                            bytes = resp.body,
                            contentType = contentType,
                            status = HttpStatusCode.fromValue(resp.status),
                        )
                    }
                }
            }
        }
        srv.start(wait = false)
        val boundPort = runBlocking { withTimeout(3_000L) { srv.engine.resolvedConnectors().first().port } }
        ingressServer = srv
        ingressPort = boundPort
        return boundPort
    }

    private suspend fun readBoundedBody(channel: ByteReadChannel, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(buf, 0, buf.size)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun runSubprocessOnce(port: Int): Int? {
        stateDir.mkdirs()
        val proc = synchronized(this) {
            if (supervisorJob == null) return null
            ProcessBuilder(binary.absolutePath).apply {
                // 清空继承环境变量，且绝不通过环境变量传递 secret（PRoot 同 UID 可读 /proc/<pid>/environ）。
                environment().clear()
                environment().putAll(
                    mapOf(
                        "PATH" to "/system/bin:/vendor/bin",
                        "HOME" to stateDir.absolutePath,
                        "TAIXU_TS_DIR" to stateDir.absolutePath,
                        "TAIXU_TS_UPSTREAM" to "127.0.0.1:$port",
                        "TAIXU_TS_HOSTNAME" to hostname,
                    ),
                )
                stateDir.parentFile?.let { parent ->
                    redirectError(ProcessBuilder.Redirect.to(File(parent, "tailscale.log")))
                }
            }.start().also { started ->
                process = started
                stdin = started.outputStream.bufferedWriter()
                sendCommand(encodeInitCommand(secret, networkJson))
            }
        }
        var loggedOut = false
        try {
            proc.inputStream.bufferedReader().forEachLine { line ->
                val next = parseEventLine(line) ?: return@forEachLine
                if (next is TailscaleNodeState.Off) loggedOut = true
                mutableState.value = next
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            onError(e)
        }
        val code = runCatching { proc.waitFor() }.getOrDefault(-1)
        synchronized(this) {
            val stopped = supervisorJob == null || process !== proc
            if (process === proc) {
                process = null
                stdin = null
            }
            return if (stopped || loggedOut) null else code
        }
    }

    private fun sendCommand(line: String) {
        require('\n' !in line && '\r' !in line) { "Control command must be a single NDJSON line" }
        val writer = stdin ?: return
        runCatching {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }.onFailure {
            runCatching { writer.close() }
        }
    }

    private fun terminateProcess(proc: Process) {
        runCatching { proc.outputStream.close() }
        if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
    }

    companion object {
        const val BINARY_NAME = "libtaixuts.so"
        const val HEADER_SECRET = "x-taixu-tailscale"
        const val HEADER_CALLER = "x-taixu-caller"
        private val CALLER_IP = Regex("[0-9A-Fa-f.:]{2,45}")
        private val HOSTNAME_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        private val json = Json { ignoreUnknownKeys = true }

        /** 构造单行安全 NDJSON 网络控制命令（防御换行符注入）。 */
        internal fun encodeNetCommand(network: String): String {
            val parsed = runCatching { json.parseToJsonElement(network) }.getOrElse { buildJsonObject {} }
            return json.encodeToString(JsonElement.serializer(), buildJsonObject { put("net", parsed) })
        }

        /** 构造首条控制命令：经 stdin 传递回环密钥与网络快照，不落入进程环境变量。 */
        internal fun encodeInitCommand(secret: String, network: String): String {
            val parsed = runCatching { json.parseToJsonElement(network) }.getOrElse { buildJsonObject {} }
            return json.encodeToString(JsonElement.serializer(), buildJsonObject { put("secret", secret); put("net", parsed) })
        }

        /** 解析子进程输出的 NDJSON 状态行；无效行返回 `null`。 */
        fun parseEventLine(line: String): TailscaleNodeState? {
            val event = runCatching { json.decodeFromString(EventPayload.serializer(), line) }.getOrNull()
                ?: return null
            return when (event.state) {
                "login" -> TailscaleNodeState.Login(event.url)
                "funnel" -> TailscaleNodeState.Funnel(event.url, event.user)
                "ready" -> TailscaleNodeState.Ready(event.url.removeSuffix("/"), event.user)
                "loggedOut" -> TailscaleNodeState.Off
                else -> TailscaleNodeState.Failed(event.message)
            }
        }
    }
}
