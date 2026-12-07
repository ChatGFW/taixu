package top.wkbin.taixu.runtime.rootfs

import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8

/**
 * 镜像仓库凭据（对齐 proot-distro 5.11.0 `de747d1`）：
 * 仅向匹配 [registry] 作用域的目标发送，避免向公共源或其他 Registry 泄露凭据。
 */
data class OciRegistryCredentials(
    val username: String,
    val password: String,
    val registry: String = DEFAULT_REGISTRY,
) {
    init {
        require(username.isNotBlank() && ':' !in username) { "用户名不能为空且不能包含 ':'" }
        require(password.isNotEmpty()) { "密码或访问令牌不能为空" }
    }

    val normalizedRegistry: String
        get() = normalizeRegistry(registry)

    fun matchesRegistry(targetRegistry: String): Boolean =
        normalizedRegistry == normalizeRegistry(targetRegistry)

    internal fun basicHeaderValue(): String =
        "Basic " + "$username:$password".encodeUtf8().base64()

    override fun toString(): String =
        "OciRegistryCredentials(username=$username, registry=$normalizedRegistry, password=***)"

    companion object {
        const val DEFAULT_REGISTRY = "docker.io"
        private val DOCKER_HUB_ALIASES = setOf("", "docker.io", "index.docker.io", "registry-1.docker.io")

        fun normalizeRegistry(raw: String): String {
            val trimmed = raw.trim().lowercase()
            return if (trimmed in DOCKER_HUB_ALIASES) DEFAULT_REGISTRY else trimmed
        }
    }
}

internal sealed interface AuthChallenge {
    data object None : AuthChallenge
    data class Basic(val realm: String?) : AuthChallenge
    data class Bearer(val realm: String, val service: String?, val scope: String?) : AuthChallenge
}

internal fun parseWwwAuthenticate(header: String?): AuthChallenge {
    val raw = header?.trim().orEmpty()
    if (raw.isEmpty()) return AuthChallenge.None
    val params = PARAM_RE.findAll(raw).associate { match ->
        match.groupValues[1].lowercase() to match.groupValues[2]
    }
    return when {
        raw.startsWith("Bearer", ignoreCase = true) -> {
            val realm = params["realm"]?.takeIf { it.isNotBlank() } ?: return AuthChallenge.None
            AuthChallenge.Bearer(realm, params["service"], params["scope"])
        }
        raw.startsWith("Basic", ignoreCase = true) -> AuthChallenge.Basic(params["realm"])
        else -> AuthChallenge.None
    }
}

private val PARAM_RE = Regex("([A-Za-z]+)=\"([^\"]*)\"")

/**
 * 对齐 proot-distro 5.10.2 (`003670b`, `193c000`) 与 5.11.0 (`de747d1`) 的鉴权流程：
 * - 支持 `/v2/` 探测识别 `Bearer` 与 `Basic` 挑战；
 * - 有作用域匹配的凭据时先执行无 scope 的账号预检，拒绝 wrong password 的 401/403（Basic 含 400）；
 * - 禁止向未启用 insecure 的明文 `http://` Bearer realm 发送凭据。
 */
internal class OciRegistryAuth(
    private val retryPolicy: OciHttpRetryPolicy,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun resolveAuthorization(
        registryBase: String,
        registryHost: String,
        repo: String,
        client: OkHttpClient,
        imageRef: String,
        credentials: OciRegistryCredentials? = null,
        knownTokenUrl: String? = null,
        knownService: String? = null,
        allowInsecureHttpRealm: Boolean = false,
    ): String {
        val scopedCreds = credentials?.takeIf { it.matchesRegistry(registryHost) }
        if (knownTokenUrl != null && knownService != null) {
            if (scopedCreds != null) {
                checkBearerCredentials(knownTokenUrl, knownService, scopedCreds, registryHost, client, imageRef)
            }
            return fetchBearerToken(knownTokenUrl, knownService, "repository:$repo:pull", scopedCreds, client, imageRef, registryHost)
        }
        return when (val challenge = probeV2(registryBase, registryHost, client, imageRef)) {
            is AuthChallenge.None -> ""
            is AuthChallenge.Bearer -> {
                validateRealmUrl(challenge.realm, allowInsecureHttpRealm)
                if (scopedCreds != null) {
                    checkBearerCredentials(challenge.realm, challenge.service, scopedCreds, registryHost, client, imageRef)
                }
                fetchBearerToken(
                    challenge.realm,
                    challenge.service,
                    challenge.scope ?: "repository:$repo:pull",
                    scopedCreds,
                    client,
                    imageRef,
                    registryHost,
                )
            }
            is AuthChallenge.Basic -> {
                if (scopedCreds == null) return ""
                checkBasicCredentials("${registryBase.trimEnd('/')}/v2/", scopedCreds, registryHost, client, imageRef)
                scopedCreds.basicHeaderValue()
            }
        }
    }

    private fun probeV2(
        registryBase: String,
        registryHost: String,
        client: OkHttpClient,
        imageRef: String,
    ): AuthChallenge {
        val url = "${registryBase.trimEnd('/')}/v2/"
        var attempt = 0
        while (true) {
            attempt++
            try {
                val request = Request.Builder().url(url).header("User-Agent", PROOT_DISTRO_USER_AGENT).build()
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    if (response.isSuccessful) return AuthChallenge.None
                    if (code == 401) return parseWwwAuthenticate(response.header("WWW-Authenticate"))
                    if (code == 403) {
                        throw OciRegistryAuthException(retryPolicy.authDeniedMessage(imageRef, code, hasCredentials = false), code)
                    }
                    if (!retryPolicy.isRetryableStatus(code, response.headers) || attempt >= retryPolicy.maxAttempts) {
                        if (code == 429) {
                            throw OciRegistryRateLimitException(
                                retryPolicy.rateLimitedMessage(imageRef, registryHost, response, hasCredentials = false),
                                retryPolicy.parseRetryAfterSeconds(response.headers),
                            )
                        }
                        error("Registry /v2/ 探测失败 HTTP $code: $url")
                    }
                    val delayMs = retryPolicy.retryDelayMillis(code, response.headers)
                    response.close()
                    Thread.sleep(delayMs)
                }
            } catch (io: IOException) {
                if (!retryPolicy.isRetryableException(io) || attempt >= retryPolicy.maxAttempts) throw io
                Thread.sleep(5_000L)
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    private fun checkBearerCredentials(
        realm: String,
        service: String?,
        creds: OciRegistryCredentials,
        registryHost: String,
        client: OkHttpClient,
        imageRef: String,
    ) {
        val url = buildTokenUrl(realm, service, scope = null)
        checkCredentialsAt(url, creds, registryHost, client, imageRef, setOf(401, 403))
    }

    private fun checkBasicCredentials(
        v2Url: String,
        creds: OciRegistryCredentials,
        registryHost: String,
        client: OkHttpClient,
        imageRef: String,
    ) {
        checkCredentialsAt(v2Url, creds, registryHost, client, imageRef, setOf(400, 401, 403))
    }

    private fun checkCredentialsAt(
        url: String,
        creds: OciRegistryCredentials,
        registryHost: String,
        client: OkHttpClient,
        imageRef: String,
        rejectedCodes: Set<Int>,
    ) {
        val request = Request.Builder().url(url)
            .header("User-Agent", PROOT_DISTRO_USER_AGENT)
            .header("Authorization", creds.basicHeaderValue())
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) return
            val code = response.code
            if (code in rejectedCodes) {
                throw OciRegistryAuthException(
                    "Registry '$registryHost' 拒绝了提供的凭据（HTTP $code），请检查用户名、密码或访问令牌。",
                    code,
                )
            }
            if (code == 429) {
                throw OciRegistryRateLimitException(
                    retryPolicy.rateLimitedMessage(imageRef, registryHost, response, hasCredentials = true),
                    retryPolicy.parseRetryAfterSeconds(response.headers),
                )
            }
            error("凭据预检失败 HTTP $code: $url")
        }
    }

    private fun fetchBearerToken(
        realm: String,
        service: String?,
        scope: String?,
        creds: OciRegistryCredentials?,
        client: OkHttpClient,
        imageRef: String,
        registryHost: String,
    ): String {
        val url = buildTokenUrl(realm, service, scope)
        val raw = retryPolicy.executeBlocking(
            requestFactory = {
                Request.Builder().url(url).header("User-Agent", PROOT_DISTRO_USER_AGENT)
                    .apply { creds?.let { header("Authorization", it.basicHeaderValue()) } }
                    .build()
            },
            client = client,
            imageRef = imageRef,
            endpointHost = registryHost,
            hasCredentials = creds != null,
        ) { response -> readMetadataBody(response.body, url) }
        val body = json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        val token = body["token"]?.jsonPrimitive?.content ?: body["access_token"]?.jsonPrimitive?.content.orEmpty()
        return if (token.isNotBlank()) "Bearer $token" else ""
    }

    private fun validateRealmUrl(realm: String, allowInsecureHttp: Boolean) {
        val parsed = realm.toHttpUrlOrNull() ?: throw IllegalStateException("无效的 Bearer realm URL: $realm")
        check(parsed.isHttps || allowInsecureHttp) {
            "安全策略拒绝向明文 HTTP 鉴权端点发送凭据：$realm"
        }
    }

    private fun buildTokenUrl(realm: String, service: String?, scope: String?): String {
        val sep = if ('?' in realm) '&' else '?'
        val params = buildList {
            service?.takeIf { it.isNotBlank() }?.let { add("service=${URLEncoder.encode(it, Charsets.UTF_8.name())}") }
            scope?.takeIf { it.isNotBlank() }?.let { add("scope=${URLEncoder.encode(it, Charsets.UTF_8.name())}") }
        }
        return if (params.isEmpty()) realm else "$realm$sep${params.joinToString("&")}"
    }
}
