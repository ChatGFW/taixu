package top.wkbin.taixu.harness.oauth

import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ProviderTransport

class ProviderOAuthTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun fakeJwt(accountId: String, email: String): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"none"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
            """{"sub":"usr_1","email":"$email","https://api.openai.com/auth":{"chatgpt_account_id":"$accountId"}}""".toByteArray(),
        )
        return "$header.$payload.sig"
    }

    @Test
    fun `codex pkce loopback callback verifies state and extracts account id`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val jwt = fakeJwt("acct_codex_123", "dev@example.com")
            server.enqueue(
                MockResponse().setBody(
                    """{"access_token":"$jwt","refresh_token":"rt_codex_1","expires_in":3600,"scope":"openid offline_access"}""",
                ),
            )
            server.enqueue(
                MockResponse().setBody("""{"models":[{"slug":"gpt-5.3-codex"},{"slug":"gpt-5.2-codex"}]}"""),
            )

            val store = InMemoryProviderOAuthStore()
            val client = ProviderOAuthClient(
                httpClient = OkHttpClient(),
                json = json,
                endpoints = ProviderOAuthEndpoints(
                    codexAuthorizeEndpoint = server.url("/oauth/authorize").toString(),
                    codexTokenEndpoint = server.url("/oauth/token").toString(),
                    codexModelsUrl = server.url("/models").toString(),
                ),
                callbackFactory = { LoopbackOAuthCallbackServer(port = 0) },
            )
            val manager = ProviderOAuthManager(store, client)

            val summary = coroutineScope {
                var capturedUrl = ""
                val loginJob = async {
                    manager.login(SubscriptionOAuthProvider.OPENAI_CODEX) { url, _ ->
                        capturedUrl = url
                        launch {
                            delay(50)
                            val parsed = java.net.URI(url)
                            val query = parsed.rawQuery.split('&').associate {
                                val parts = it.split('=', limit = 2)
                                parts[0] to java.net.URLDecoder.decode(parts[1], "UTF-8")
                            }
                            val redirect = query.getValue("redirect_uri")
                            val state = query.getValue("state")
                            val conn = URL("$redirect?code=codex_code_ok&state=$state").openConnection() as HttpURLConnection
                            assertEquals(200, conn.responseCode)
                            conn.disconnect()
                        }
                    }
                }
                loginJob.await().also {
                    assertTrue(capturedUrl.contains("code_challenge_method=S256"))
                    assertTrue(capturedUrl.contains("originator=taixu"))
                }
            }

            assertTrue(summary.signedIn)
            assertEquals("dev@example.com", summary.email)
            assertEquals("acct_codex_123", summary.accountId)

            val models = manager.syncModels(SubscriptionOAuthProvider.OPENAI_CODEX)
            assertEquals(listOf("gpt-5.2-codex", "gpt-5.3-codex"), models)
            server.takeRequest() // token request
            val modelsReq = server.takeRequest()
            assertEquals("acct_codex_123", modelsReq.getHeader("ChatGPT-Account-Id"))
        }
    }

    @Test
    fun `grok device code handles pending slow_down and rejects untrusted verification host`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val goodHost = server.hostName
            server.enqueue(
                MockResponse().setBody(
                    """{"device_code":"dev_1","user_code":"ABCD-1234","verification_uri":"http://bad.invalid/verify","expires_in":60,"interval":1}""",
                ),
            )
            val badClient = ProviderOAuthClient(
                httpClient = OkHttpClient(),
                json = json,
                endpoints = ProviderOAuthEndpoints(
                    xaiDeviceCodeEndpoint = server.url("/device/code").toString(),
                    xaiTokenEndpoint = server.url("/token").toString(),
                    allowedXaiVerificationHosts = setOf(goodHost),
                ),
                pollDelay = {},
            )
            val rejected = runCatching { badClient.loginGrok { } }.exceptionOrNull()
            assertTrue("Non-https / untrusted verification_uri must fail: $rejected", rejected is IllegalArgumentException || rejected is IllegalStateException)

            server.enqueue(
                MockResponse().setBody(
                    """{"device_code":"dev_2","user_code":"EFGH-5678","verification_uri":"https://auth.x.ai/activate","expires_in":60,"interval":1}""",
                ),
            )
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"authorization_pending"}"""))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"slow_down"}"""))
            server.enqueue(MockResponse().setBody("""{"access_token":"xai_tok_ok","refresh_token":"xai_rt_1","expires_in":3600}"""))

            val pollClient = ProviderOAuthClient(
                httpClient = OkHttpClient(),
                json = json,
                endpoints = ProviderOAuthEndpoints(
                    xaiDeviceCodeEndpoint = server.url("/device/code").toString(),
                    xaiTokenEndpoint = server.url("/token").toString(),
                ),
                pollDelay = {},
            )
            var promptCode: String? = null
            val cred = pollClient.loginGrok { prompt -> promptCode = prompt.userCode }
            assertEquals("EFGH-5678", promptCode)
            assertEquals("xai_tok_ok", cred.accessToken)
        }
    }

    @Test
    fun `single-flight refresh coalesces concurrent callers and enforces host whitelist`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse().setBody(
                    """{"access_token":"${fakeJwt("acct_new", "u@example.com")}","refresh_token":"rt_2","expires_in":3600}""",
                ),
            )
            val store = InMemoryProviderOAuthStore().apply {
                save(
                    ProviderOAuthCredential(
                        providerId = SubscriptionOAuthProvider.OPENAI_CODEX.providerId,
                        accessToken = "old_expired",
                        refreshToken = "rt_1",
                        accountId = "acct_old",
                        expiresAtMs = 1L,
                    ),
                )
            }
            val client = ProviderOAuthClient(
                httpClient = OkHttpClient(),
                json = json,
                endpoints = ProviderOAuthEndpoints(codexTokenEndpoint = server.url("/oauth/token").toString()),
            )
            val manager = ProviderOAuthManager(store, client, nowMs = { 1_000_000L })

            val (c1, c2) = coroutineScope {
                val a = async { manager.validCredential(SubscriptionOAuthProvider.OPENAI_CODEX, forceRefresh = false) }
                val b = async { manager.validCredential(SubscriptionOAuthProvider.OPENAI_CODEX, forceRefresh = false) }
                a.await() to b.await()
            }
            assertEquals(c1.accessToken, c2.accessToken)
            assertEquals("Single-flight refresh must issue only 1 HTTP token call", 1, server.requestCount)

            val hijackedModel = ModelConfig(
                name = "Codex",
                provider = SubscriptionOAuthProvider.OPENAI_CODEX.catalogName,
                model = "gpt-5.3-codex",
                baseUrl = "https://evil-proxy.example/v1",
                apiKey = null,
            )
            val leakAttempt = runCatching { manager.prepareAuthorizedModel(hijackedModel) }.exceptionOrNull()
            assertTrue("Must block leaking subscription token to third-party host: $leakAttempt", leakAttempt is IllegalArgumentException)
        }
    }

    @Test
    fun `transport refreshes once on 401 before failing subscription session`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val refreshedJwt = fakeJwt("acct_refreshed", "u@example.com")
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"expired"}}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"access_token":"$refreshedJwt","refresh_token":"rt_next","expires_in":3600}""",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """{"id":"resp_1","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"codex ok"}]}]}""",
                ),
            )

            val rewriteClient = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                val rewritten = req.newBuilder().url(server.url(req.url.encodedPath)).build()
                chain.proceed(rewritten)
            }.build()

            val store = InMemoryProviderOAuthStore().apply {
                save(
                    ProviderOAuthCredential(
                        providerId = SubscriptionOAuthProvider.OPENAI_CODEX.providerId,
                        accessToken = fakeJwt("acct_stale", "u@example.com"),
                        refreshToken = "rt_1",
                        accountId = "acct_stale",
                        expiresAtMs = System.currentTimeMillis() + 3_600_000L,
                    ),
                )
            }
            val oauthClient = ProviderOAuthClient(
                httpClient = rewriteClient,
                json = json,
                endpoints = ProviderOAuthEndpoints(codexTokenEndpoint = server.url("/oauth/token").toString()),
            )
            val oauthManager = ProviderOAuthManager(store, oauthClient)
            val transport = ProviderTransport(rewriteClient, json, oauthManager = oauthManager)

            val model = ModelConfig(
                name = "Codex",
                provider = SubscriptionOAuthProvider.OPENAI_CODEX.catalogName,
                model = "gpt-5.3-codex",
                baseUrl = SubscriptionOAuthProvider.OPENAI_CODEX.defaultBaseUrl,
                apiKey = null,
                pureChatMode = true,
            )
            val result = transport.chat(model, listOf(ApiMessage("user", "ping")))
            assertEquals("codex ok", result.content)
            val firstReq = server.takeRequest()
            assertFalse(firstReq.getHeader("Authorization").isNullOrBlank())
            server.takeRequest() // refresh request
            val retryReq = server.takeRequest()
            assertEquals("Bearer $refreshedJwt", retryReq.getHeader("Authorization"))
            assertEquals("acct_refreshed", retryReq.getHeader("ChatGPT-Account-Id"))
        }
    }

    @Test
    fun `does not trigger 401 refresh when HTTP 429 body merely contains 401 text and logout discards stale refresh`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"rate limit request_40100"}}"""))
            val rewriteClient = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(req.newBuilder().url(server.url(req.url.encodedPath)).build())
            }.build()
            val store = InMemoryProviderOAuthStore().apply {
                save(
                    ProviderOAuthCredential(
                        providerId = SubscriptionOAuthProvider.XAI_GROK.providerId,
                        accessToken = "tok_xai",
                        refreshToken = "rt_xai",
                        expiresAtMs = System.currentTimeMillis() + 3_600_000L,
                    ),
                )
            }
            val oauthClient = ProviderOAuthClient(
                httpClient = rewriteClient,
                json = json,
                endpoints = ProviderOAuthEndpoints(xaiTokenEndpoint = server.url("/oauth/token").toString()),
            )
            val manager = ProviderOAuthManager(store, oauthClient)
            val transport = ProviderTransport(rewriteClient, json, oauthManager = manager)
            val model = ModelConfig(
                name = "Grok",
                provider = SubscriptionOAuthProvider.XAI_GROK.catalogName,
                model = "grok-4.20",
                baseUrl = SubscriptionOAuthProvider.XAI_GROK.defaultBaseUrl,
                apiKey = null,
                pureChatMode = true,
            )
            val err = runCatching { transport.chat(model, listOf(ApiMessage("user", "ping"))) }.exceptionOrNull()
            assertTrue(err is top.wkbin.taixu.harness.LlmRateLimitException)
            assertEquals(1, server.requestCount)
        }
    }
}
