package top.wkbin.taixu.harness.remote

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 已授权远程 OAuth 客户端的展示元数据与令牌鉴权引用。 */
data class RemoteOAuthClientInfo(val id: String, val name: String, val host: String, val approvedAt: Long, val lastUsedAt: Long?)
data class RemoteOAuthClientRef(val id: String, val name: String)

/**
 * 手机端 OAuth 2.1 授权服务（授权码 + PKCE S256 + 动态客户端登记）：
 * 仅在手机侧签发与校验令牌，网关/中继只做透传、不持有任何令牌明文。
 * 存储中只保留访问令牌与刷新令牌的 SHA-256 摘要，并支持刷新令牌轮换。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class RemoteOAuthServer(
    private val issuer: () -> String?,
    private val resourcePath: String = "/mcp",
    private val load: () -> String? = { null },
    private val save: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = 5,
    private val lockMs: Long = 60_000L,
) {
    @Serializable
    private data class ClientRecord(
        val id: String, val name: String, val redirects: List<String>, val createdAt: Long,
        val approvedAt: Long? = null, val lastUsedAt: Long? = null,
        val accessHash: String? = null, val accessExpires: Long = 0L,
        val refreshHash: String? = null, val refreshExpires: Long = 0L,
        val previousRefreshHash: String? = null,
    )

    @Serializable
    private data class StoredState(val clients: List<ClientRecord> = emptyList())

    private class PendingCode(val clientId: String, val redirect: String, val challenge: String, val expiresAt: Long)
    private class CsrfEntry(val clientId: String, val redirect: String, val challenge: String, val cookieHash: String, val expiresAt: Long)
    private class LockoutBucket(var failures: Int = 0, var lockedUntil: Long = 0L)
    private class AuthRequest(val client: ClientRecord, val redirect: String, val state: String?, val challenge: String)

    private val random = SecureRandom()
    private val clientMap = LinkedHashMap<String, ClientRecord>()
    private val pendingSources = HashMap<String, String>()
    private val pendingCodes = HashMap<String, PendingCode>()
    private val csrfBuckets = LinkedHashMap<String, LinkedHashMap<String, CsrfEntry>>()
    private val lockouts = LinkedHashMap<String, LockoutBucket>()
    private val regWindows = LinkedHashMap<String, MutableList<Long>>()
    private val lastSavedUse = HashMap<String, Long>()

    private val mutableCode = MutableStateFlow(newDigits())
    /** 手机界面展示的 6 位一次性授权码。 */
    val code: StateFlow<String> = mutableCode.asStateFlow()

    private val mutableClients = MutableStateFlow<List<RemoteOAuthClientInfo>>(emptyList())
    val clients: StateFlow<List<RemoteOAuthClientInfo>> = mutableClients.asStateFlow()

    init {
        runCatching { load()?.let { json.decodeFromString(StoredState.serializer(), it) } }
            .getOrNull()
            ?.clients
            ?.forEach { clientMap[it.id] = it }
        publish()
    }

    /** 主动轮换 6 位授权码（每次成功授权后亦会自动轮换）。 */
    fun newCode() {
        mutableCode.value = newDigits()
    }

    @Synchronized
    fun remove(id: String) { pendingSources.remove(id); if (clientMap.remove(id) != null) { publish(); persistOrThrow() } }

    @Synchronized
    fun revokeAll() { clientMap.entries.removeAll { it.value.approvedAt != null }; pendingCodes.clear(); csrfBuckets.clear(); publish(); persistOrThrow() }

    /** 生成符合 MCP 授权规范的 401 `WWW-Authenticate` 响应头。 */
    fun challenge(): String = issuer()?.let { "Bearer resource_metadata=\"$it$RESOURCE_METADATA\"" } ?: "Bearer"

    fun accepts(token: String): Boolean = clientFor(token) != null

    @Synchronized
    fun clientFor(token: String): RemoteOAuthClientRef? {
        if (issuer() == null) return null
        val now = clock()
        val digest = sha256Hex(token)
        val matched = clientMap.values.firstOrNull {
            it.accessHash != null && RemoteCrypto.constantTimeEquals(it.accessHash, digest) && it.accessExpires > now
        } ?: return null
        clientMap[matched.id] = matched.copy(lastUsedAt = now)
        if (now - (lastSavedUse[matched.id] ?: 0L) > LAST_USED_PERSIST_INTERVAL_MS) {
            lastSavedUse[matched.id] = now; publish(); runCatching { persistOrThrow() }
        } else publish()
        return RemoteOAuthClientRef(matched.id, matched.name)
    }

    /** 若请求路径属于 OAuth 端点则返回响应；否则返回 `null`。 */
    fun handle(req: RemoteHttpRequest): RemoteHttpResponse? {
        if (!owns(req.path)) return null
        if (req.body.size > MAX_OAUTH_BODY_BYTES) return oauthError(413, "invalid_request", "Request body too large")
        val base = issuer() ?: return notFound()
        return when (req.path) {
            RESOURCE_METADATA, "$RESOURCE_METADATA$resourcePath" -> requireMethod(req, "GET") {
                jsonResponse(200, buildJsonObject {
                    put("resource", base + resourcePath)
                    putJsonArray("authorization_servers") { add(JsonPrimitive(base)) }
                    putJsonArray("bearer_methods_supported") { add(JsonPrimitive("header")) }
                })
            }
            SERVER_METADATA -> requireMethod(req, "GET") { jsonResponse(200, serverMetadata(base)) }
            REGISTER -> requireMethod(req, "POST") { registerClient(req) }
            AUTHORIZE -> when (req.method.uppercase()) {
                "GET" -> renderAuthorizePage(req, RemoteOAuthHtml.parseForm(req.query), error = null)
                "POST" -> submitAuthorize(req, base)
                else -> methodNotAllowed("GET, POST")
            }
            TOKEN -> requireMethod(req, "POST") { exchangeToken(RemoteOAuthHtml.parseForm(req.body.toString(Charsets.UTF_8))) }
            else -> notFound()
        }
    }

    private fun serverMetadata(base: String): JsonObject = buildJsonObject {
        put("issuer", base); put("authorization_endpoint", base + AUTHORIZE)
        put("token_endpoint", base + TOKEN); put("registration_endpoint", base + REGISTER)
        putJsonArray("response_types_supported") { add(JsonPrimitive("code")) }
        putJsonArray("grant_types_supported") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
        putJsonArray("code_challenge_methods_supported") { add(JsonPrimitive("S256")) }
        putJsonArray("token_endpoint_auth_methods_supported") { add(JsonPrimitive("none")) }
        put("authorization_response_iss_parameter_supported", true)
    }

    private fun registerClient(req: RemoteHttpRequest): RemoteHttpResponse {
        val obj = runCatching { json.parseToJsonElement(req.body.toString(Charsets.UTF_8)) as JsonObject }.getOrNull()
            ?: return oauthError(400, "invalid_client_metadata", "Body must be a JSON object")
        val redirects = (obj["redirect_uris"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            .orEmpty()
        if (redirects.isEmpty() || redirects.size > 10 || !redirects.all(RemoteOAuthHtml::isValidRedirect)) {
            return oauthError(400, "invalid_redirect_uri", "redirect_uris must be https or loopback http URLs")
        }
        val name = (obj["client_name"] as? JsonPrimitive)?.content?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
            ?: URI(redirects.first()).host
        val client = ClientRecord(randomToken(16), name, redirects, clock())
        synchronized(this) {
            val now = clock(); val srcKey = normalizedSource(req.source) ?: "remote"
            if (!admitRegistrationLocked(srcKey, now)) return oauthError(429, "too_many_requests", "Too many registration attempts")
            clientMap.entries.removeAll { e -> (e.value.approvedAt == null && now - e.value.createdAt > PENDING_CLIENT_TTL_MS).also { if (it) pendingSources.remove(e.key) } }
            val pendingForSrc = clientMap.values.count { it.approvedAt == null && (pendingSources[it.id] ?: "remote") == srcKey }
            if (pendingForSrc >= MAX_PENDING_PER_SOURCE || clientMap.values.count { it.approvedAt == null } >= MAX_PENDING_CLIENTS) return oauthError(429, "too_many_requests", "Pending client limit reached")
            clientMap[client.id] = client; pendingSources[client.id] = srcKey
            try { persistOrThrow(); publish() } catch (e: Throwable) { clientMap.remove(client.id); pendingSources.remove(client.id); publish(); throw e }
        }
        return jsonResponse(201, buildJsonObject {
            put("client_id", client.id); put("client_name", client.name)
            putJsonArray("redirect_uris") { redirects.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("grant_types") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
            putJsonArray("response_types") { add(JsonPrimitive("code")) }
            put("token_endpoint_auth_method", "none"); put("client_id_issued_at", client.createdAt / 1000L)
        })
    }

    private fun parseAuthRequest(params: Map<String, String>): Pair<AuthRequest?, String?> {
        val client = synchronized(this) { params["client_id"]?.let { clientMap[it] } } ?: return null to "unknown_client"
        val redirect = params["redirect_uri"] ?: client.redirects.singleOrNull() ?: return null to "bad_redirect"
        if (redirect !in client.redirects) return null to "bad_redirect"
        if (params["response_type"] != "code") return null to "bad_request"
        val challenge = params["code_challenge"]?.takeIf { PKCE_CHALLENGE.matches(it) } ?: return null to "bad_request"
        if (params["code_challenge_method"] != "S256") return null to "bad_request"
        return AuthRequest(client, redirect, params["state"]?.take(1024), challenge) to null
    }

    private fun renderAuthorizePage(
        req: RemoteHttpRequest,
        params: Map<String, String>,
        error: String?,
    ): RemoteHttpResponse {
        val zh = RemoteOAuthHtml.isChinese(req.header("Accept-Language"))
        val (auth, problem) = parseAuthRequest(params)
        if (auth == null) {
            return RemoteHttpResponse.html(400, RemoteOAuthHtml.renderErrorPage(zh, problem), RemoteOAuthHtml.AUTH_SECURITY_HEADERS)
        }
        val now = clock()
        val bucketKey = lockoutKey(req, auth.client.id)
        val existingCookie = RemoteOAuthHtml.extractCookie(req.header("Cookie"), CSRF_COOKIE_NAME)?.takeIf { it.length >= 24 }
        val csrfCookie = existingCookie ?: randomToken(24)
        val csrf = synchronized(this) { issueCsrfLocked(bucketKey, auth, sha256Hex(csrfCookie), now) }
        val hidden = listOf(
            "client_id" to auth.client.id, "redirect_uri" to auth.redirect, "response_type" to "code",
            "code_challenge" to auth.challenge, "code_challenge_method" to "S256", "csrf_token" to csrf,
        ) + (auth.state?.let { listOf("state" to it) } ?: emptyList())
        val locked = synchronized(this) { (lockouts[bucketKey]?.lockedUntil ?: 0L) > now }
        val host = URI(auth.redirect).host ?: auth.redirect
        val page = RemoteOAuthHtml.renderConsentPage(zh, auth.client.name, host, hidden, AUTHORIZE, error, locked)
        val headers = if (existingCookie != null) RemoteOAuthHtml.AUTH_SECURITY_HEADERS else {
            val secureAttr = if (issuer()?.startsWith("https://", true) == true) "; Secure" else ""
            RemoteOAuthHtml.AUTH_SECURITY_HEADERS + ("Set-Cookie" to "$CSRF_COOKIE_NAME=$csrfCookie; HttpOnly; SameSite=Strict; Path=$AUTHORIZE$secureAttr")
        }
        return RemoteHttpResponse.html(if (error != null) 400 else 200, page, headers)
    }

    private fun submitAuthorize(req: RemoteHttpRequest, base: String): RemoteHttpResponse {
        val params = RemoteOAuthHtml.parseForm(req.body.toString(Charsets.UTF_8))
        val (auth, _) = parseAuthRequest(params)
        if (auth == null) return renderAuthorizePage(req, params, error = null)
        val zh = RemoteOAuthHtml.isChinese(req.header("Accept-Language"))
        val origin = req.header("Origin")
        val fetchSite = req.header("Sec-Fetch-Site")
        if ((origin != null && !RemoteOAuthHtml.sameOrigin(origin, base)) ||
            (fetchSite != null && fetchSite.lowercase() !in setOf("same-origin", "none"))
        ) {
            return RemoteHttpResponse.html(403, RemoteOAuthHtml.renderErrorPage(zh, "bad_csrf"), RemoteOAuthHtml.AUTH_SECURITY_HEADERS)
        }
        val now = clock()
        val bucketKey = lockoutKey(req, auth.client.id)
        val cookieVal = RemoteOAuthHtml.extractCookie(req.header("Cookie"), CSRF_COOKIE_NAME)
        val csrfOk = cookieVal != null && synchronized(this) { consumeCsrfLocked(bucketKey, params["csrf_token"], sha256Hex(cookieVal), auth, now) }
        if (!csrfOk) {
            return RemoteHttpResponse.html(403, RemoteOAuthHtml.renderErrorPage(zh, "bad_csrf"), RemoteOAuthHtml.AUTH_SECURITY_HEADERS)
        }
        if (params["action"] != "allow") return redirect(auth, base, "error" to "access_denied")
        val given = params["code"].orEmpty().filter { it.isDigit() }
        synchronized(this) {
            val bucket = lockoutBucketLocked(bucketKey)
            if (bucket.lockedUntil > now) return renderAuthorizePage(req, params, error = "locked")
            if (given.length != 6 || !RemoteCrypto.constantTimeEquals(given, code.value)) {
                bucket.failures++
                if (bucket.failures >= maxFailures) { bucket.failures = 0; bucket.lockedUntil = now + lockMs; newCode() }
                return renderAuthorizePage(req, params, error = "wrong")
            }
            lockouts.remove(bucketKey); newCode()
            pendingCodes.entries.removeAll { it.value.expiresAt < now }
            val issuedCode = randomToken(32)
            pendingCodes[sha256Hex(issuedCode)] = PendingCode(auth.client.id, auth.redirect, auth.challenge, now + CODE_TTL_MS)
            return redirect(auth, base, "code" to issuedCode)
        }
    }

    private fun exchangeToken(params: Map<String, String>): RemoteHttpResponse {
        val now = clock()
        val clientId = params["client_id"] ?: return oauthError(400, "invalid_client", "client_id is required")
        synchronized(this) {
            val client = clientMap[clientId] ?: return oauthError(400, "invalid_client", "Unknown client")
            return when (params["grant_type"]) {
                "authorization_code" -> {
                    val issued = params["code"]?.let { pendingCodes.remove(sha256Hex(it)) }
                    if (issued == null || issued.expiresAt < now || issued.clientId != clientId) {
                        return oauthError(400, "invalid_grant", "Authorization code is invalid or expired")
                    }
                    if (params["redirect_uri"] != issued.redirect) {
                        return oauthError(400, "invalid_grant", "redirect_uri does not match")
                    }
                    val verifier = params["code_verifier"]
                        ?: return oauthError(400, "invalid_grant", "code_verifier is required")
                    if (!RemoteCrypto.constantTimeEquals(pkceS256(verifier), issued.challenge)) {
                        return oauthError(400, "invalid_grant", "PKCE verification failed")
                    }
                    issueTokens(client.copy(approvedAt = client.approvedAt ?: now), now)
                }
                "refresh_token" -> {
                    val givenHash = params["refresh_token"]?.let(::sha256Hex)
                    if (givenHash != null && client.previousRefreshHash != null &&
                        RemoteCrypto.constantTimeEquals(givenHash, client.previousRefreshHash)
                    ) {
                        clientMap.remove(client.id); pendingSources.remove(client.id); publish(); persistOrThrow()
                        return oauthError(400, "invalid_grant", "Refresh token reuse detected")
                    }
                    if (givenHash == null || client.refreshHash == null ||
                        !RemoteCrypto.constantTimeEquals(givenHash, client.refreshHash) || client.refreshExpires < now
                    ) return oauthError(400, "invalid_grant", "Refresh token is invalid or expired")
                    issueTokens(client, now)
                }
                else -> oauthError(400, "unsupported_grant_type", "Only authorization_code and refresh_token are supported")
            }
        }
    }

    private fun issueTokens(client: ClientRecord, now: Long): RemoteHttpResponse {
        val access = randomToken(32); val refresh = randomToken(32)
        val previous = clientMap[client.id]
        clientMap[client.id] = client.copy(
            accessHash = sha256Hex(access), accessExpires = now + ACCESS_TTL_MS,
            refreshHash = sha256Hex(refresh), refreshExpires = now + REFRESH_TTL_MS,
            previousRefreshHash = client.refreshHash,
        )
        try { persistOrThrow(); pendingSources.remove(client.id); publish() }
        catch (e: Throwable) { if (previous != null) clientMap[client.id] = previous else clientMap.remove(client.id); publish(); throw e }
        return jsonResponse(200, buildJsonObject {
            put("access_token", access); put("token_type", "Bearer")
            put("expires_in", ACCESS_TTL_MS / 1000L); put("refresh_token", refresh)
        })
    }

    private fun issueCsrfLocked(bucketKey: String, auth: AuthRequest, cookieHash: String, now: Long): String {
        val bucket = csrfBuckets.getOrPut(bucketKey) {
            while (csrfBuckets.size >= MAX_CSRF_BUCKETS) csrfBuckets.remove(csrfBuckets.keys.first())
            LinkedHashMap()
        }
        bucket.entries.removeAll { it.value.expiresAt < now }
        while (bucket.size >= MAX_CSRF_PER_BUCKET) bucket.remove(bucket.keys.first())
        return randomToken(24).also { token ->
            bucket[sha256Hex(token)] = CsrfEntry(auth.client.id, auth.redirect, auth.challenge, cookieHash, now + CSRF_TTL_MS)
        }
    }

    private fun consumeCsrfLocked(bucketKey: String, raw: String?, cookieHash: String, auth: AuthRequest, now: Long): Boolean {
        val token = raw?.takeIf { it.isNotEmpty() } ?: return false
        val bucket = csrfBuckets[bucketKey] ?: return false
        val entry = bucket.remove(sha256Hex(token)) ?: return false
        if (bucket.isEmpty()) csrfBuckets.remove(bucketKey)
        return entry.expiresAt >= now && entry.clientId == auth.client.id && entry.redirect == auth.redirect &&
            entry.challenge == auth.challenge && RemoteCrypto.constantTimeEquals(entry.cookieHash, cookieHash)
    }

    private fun normalizedSource(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s == "remote" || s.endsWith('|') || s.endsWith("|?")) return null
        return s
    }

    private fun lockoutKey(req: RemoteHttpRequest, clientId: String): String = normalizedSource(req.source) ?: "client:$clientId"

    private fun lockoutBucketLocked(key: String): LockoutBucket = lockouts.getOrPut(key) {
        while (lockouts.size >= MAX_LOCKOUT_BUCKETS) lockouts.remove(lockouts.keys.first())
        LockoutBucket()
    }

    private fun admitRegistrationLocked(source: String, now: Long): Boolean {
        val key = source.ifBlank { "remote" }
        val list = regWindows.getOrPut(key) { mutableListOf() }
        list.removeAll { now - it > REG_WINDOW_MS }
        if (list.size >= MAX_REG_PER_WINDOW) return false
        list += now
        return true
    }

    private fun persistOrThrow() {
        save(json.encodeToString(StoredState.serializer(), StoredState(clientMap.values.toList())))
    }

    private fun redirect(auth: AuthRequest, base: String, result: Pair<String, String>): RemoteHttpResponse {
        val qs = listOfNotNull(result, auth.state?.let { "state" to it }, "iss" to base)
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val sep = if ('?' in auth.redirect) '&' else '?'
        return RemoteHttpResponse.empty(302, mapOf("Location" to "${auth.redirect}$sep$qs"))
    }

    private fun publish() {
        mutableClients.value = clientMap.values
            .filter { it.approvedAt != null }
            .sortedByDescending { it.approvedAt }
            .map { RemoteOAuthClientInfo(it.id, it.name, URI(it.redirects.first()).host.orEmpty(), it.approvedAt!!, it.lastUsedAt) }
    }

    private fun newDigits(): String = (0 until 6).joinToString("") { random.nextInt(10).toString() }

    private fun randomToken(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private fun requireMethod(req: RemoteHttpRequest, method: String, block: () -> RemoteHttpResponse): RemoteHttpResponse =
        if (req.method.equals(method, ignoreCase = true)) block() else methodNotAllowed(method)
    private fun methodNotAllowed(allow: String) = oauthError(405, "invalid_request", "Method not allowed", mapOf("Allow" to allow))
    private fun notFound() = oauthError(404, "not_found", "No such endpoint")
    private fun jsonResponse(status: Int, obj: JsonObject) = RemoteHttpResponse.json(status, obj.toString())
    private fun oauthError(status: Int, error: String, description: String, headers: Map<String, String> = emptyMap()) =
        RemoteHttpResponse.json(status, buildJsonObject { put("error", error); put("error_description", description) }.toString(), headers)

    companion object {
        const val RESOURCE_METADATA = "/.well-known/oauth-protected-resource"; const val SERVER_METADATA = "/.well-known/oauth-authorization-server"
        const val REGISTER = "/oauth/register"; const val AUTHORIZE = "/oauth/authorize"; const val TOKEN = "/oauth/token"
        private const val DAY_MS = 24L * 3600_000L; const val ACCESS_TTL_MS = 3600_000L; const val REFRESH_TTL_MS = 90L * DAY_MS
        private const val CODE_TTL_MS = 5L * 60_000L; private const val CSRF_TTL_MS = 10L * 60_000L
        private const val PENDING_CLIENT_TTL_MS = 15L * 60_000L; private const val REG_WINDOW_MS = 10L * 60_000L
        private const val MAX_REG_PER_WINDOW = 10; private const val MAX_CSRF_BUCKETS = 64
        private const val MAX_CSRF_PER_BUCKET = 8; private const val MAX_OAUTH_BODY_BYTES = 32 * 1024
        private const val MAX_LOCKOUT_BUCKETS = 256; private const val LAST_USED_PERSIST_INTERVAL_MS = 10L * 60_000L
        private const val MAX_PENDING_CLIENTS = 64; private const val MAX_PENDING_PER_SOURCE = 4
        private const val CSRF_COOKIE_NAME = "taixu_oauth_csrf"
        private val PKCE_CHALLENGE = Regex("[A-Za-z0-9_-]{43,128}")
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        fun owns(path: String): Boolean = path.startsWith(RESOURCE_METADATA) || path == SERVER_METADATA || path.startsWith("/oauth/")
        fun sha256Hex(raw: String): String = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        fun pkceS256(verifier: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }
}
