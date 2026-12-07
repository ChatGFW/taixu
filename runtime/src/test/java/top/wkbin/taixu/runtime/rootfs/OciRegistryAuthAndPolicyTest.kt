package top.wkbin.taixu.runtime.rootfs

import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OciRegistryAuthAndPolicyTest {

    @Test
    fun retryAfterParsingAndStatusPolicyMatchUpstream5101() {
        val fixedNow = 1_700_000_000_000L
        val policy = OciHttpRetryPolicy(
            maxAttempts = 3,
            baseRetryDelayMillis = 5_000L,
            nowEpochMillis = { fixedNow },
        )

        assertEquals(12.0, policy.parseRetryAfterSeconds(Headers.headersOf("Retry-After", "12"))!!, 0.01)
        assertEquals(Double.POSITIVE_INFINITY, policy.parseRetryAfterSeconds(Headers.headersOf("Retry-After", "9".repeat(500)))!!, 0.0)
        assertNull(policy.parseRetryAfterSeconds(Headers.headersOf("Retry-After", "not-a-date")))
        assertEquals(0.0, policy.parseRetryAfterSeconds(Headers.headersOf("Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT"))!!, 0.01)
        val futurePlus30 = "Tue, 14 Nov 2023 22:13:50 GMT" // 1_700_000_030_000 ms
        assertEquals(30.0, policy.parseRetryAfterSeconds(Headers.headersOf("Retry-After", futurePlus30))!!, 0.5)

        // 500 ignores Retry-After; 503 honours it up to 60s
        assertEquals(5_000L, policy.retryDelayMillis(500, Headers.headersOf("Retry-After", "45")))
        assertEquals(45_000L, policy.retryDelayMillis(503, Headers.headersOf("Retry-After", "45")))
        assertTrue(policy.isRetryableStatus(503, Headers.headersOf("Retry-After", "60")))
        assertFalse(policy.isRetryableStatus(503, Headers.headersOf("Retry-After", "61")))

        // Spent quota headers
        assertTrue(policy.isQuotaSpent(Headers.headersOf("RateLimit-Remaining", "0;w=3600")))
        assertTrue(policy.isQuotaSpent(Headers.headersOf("X-RateLimit-Remaining", "0")))
        assertFalse(policy.isQuotaSpent(Headers.headersOf("RateLimit-Remaining", "10;w=3600")))
        assertFalse(policy.isRetryableStatus(429, Headers.headersOf("RateLimit-Remaining", "0;w=3600")))
        assertTrue(policy.isRetryableStatus(429, Headers.headersOf("RateLimit-Remaining", "10;w=3600")))
    }

    @Test
    fun bearerPrecheckOrderAndRejectionNeverLeakPassword() {
        MockWebServer().use { server ->
            val auth = OciRegistryAuth(OciHttpRetryPolicy(maxAttempts = 1))
            val creds = OciRegistryCredentials("alice", "s3cr3t-password", "docker.io")

            // Case 1: valid pre-check then scoped token
            server.enqueue(MockResponse().setBody("""{"token":"check-ok"}"""))
            server.enqueue(MockResponse().setBody("""{"token":"scoped-jwt"}"""))
            val header = auth.resolveAuthorization(
                registryBase = server.url("").toString().trimEnd('/'),
                registryHost = "docker.io",
                repo = "library/ubuntu",
                client = OkHttpClient(),
                imageRef = "ubuntu:24.04",
                credentials = creds,
                knownTokenUrl = server.url("/token").toString(),
                knownService = "registry.docker.io",
            )
            assertEquals("Bearer scoped-jwt", header)
            val precheckReq = server.takeRequest()
            val scopedReq = server.takeRequest()
            assertNull(precheckReq.requestUrl?.queryParameter("scope"))
            assertEquals("registry.docker.io", precheckReq.requestUrl?.queryParameter("service"))
            assertEquals(creds.basicHeaderValue(), precheckReq.getHeader("Authorization"))
            assertEquals("repository:library/ubuntu:pull", scopedReq.requestUrl?.queryParameter("scope"))

            // Case 2: 401 and 403 at pre-check stop immediately without leaking password
            listOf(401, 403).forEach { code ->
                server.enqueue(MockResponse().setResponseCode(code))
                val err = assertThrows(OciRegistryAuthException::class.java) {
                    auth.resolveAuthorization(
                        registryBase = server.url("").toString().trimEnd('/'),
                        registryHost = "docker.io",
                        repo = "library/ubuntu",
                        client = OkHttpClient(),
                        imageRef = "ubuntu:24.04",
                        credentials = creds,
                        knownTokenUrl = server.url("/token").toString(),
                        knownService = "registry.docker.io",
                    )
                }
                assertEquals(code, err.statusCode)
                assertFalse(err.message!!.contains("s3cr3t-password"))
                assertFalse(creds.toString().contains("s3cr3t-password"))
                server.takeRequest()
            }
        }
    }

    @Test
    fun basicChallengeChecksAndRejects400And401And403() {
        MockWebServer().use { server ->
            val auth = OciRegistryAuth(OciHttpRetryPolicy(maxAttempts = 1))
            val creds = OciRegistryCredentials("user1", "pass1", server.hostName)
            val base = server.url("").toString().trimEnd('/')

            // 200 after Basic pre-check
            server.enqueue(MockResponse().setResponseCode(401).setHeader("WWW-Authenticate", "Basic realm=\"Test\""))
            server.enqueue(MockResponse().setResponseCode(200))
            val resolved = auth.resolveAuthorization(base, server.hostName, "team/app", OkHttpClient(), "${server.hostName}/team/app:1", creds)
            assertEquals(creds.basicHeaderValue(), resolved)
            assertNull(server.takeRequest().getHeader("Authorization"))
            assertEquals(creds.basicHeaderValue(), server.takeRequest().getHeader("Authorization"))

            // ECR-style 400 / 401 / 403 rejection
            listOf(400, 401, 403).forEach { rejectCode ->
                server.enqueue(MockResponse().setResponseCode(401).setHeader("WWW-Authenticate", "Basic realm=\"Test\""))
                server.enqueue(MockResponse().setResponseCode(rejectCode))
                val err = assertThrows(OciRegistryAuthException::class.java) {
                    auth.resolveAuthorization(base, server.hostName, "team/app", OkHttpClient(), "${server.hostName}/team/app:1", creds)
                }
                assertEquals(rejectCode, err.statusCode)
                server.takeRequest()
                server.takeRequest()
            }
        }
    }

    @Test
    fun credentialScopingDropsForeignRegistryAndRejectsPlaintextBearerRealm() {
        MockWebServer().use { server ->
            val auth = OciRegistryAuth(OciHttpRetryPolicy(maxAttempts = 1))
            val dockerCreds = OciRegistryCredentials("alice", "secret", "index.docker.io")
            assertTrue(dockerCreds.matchesRegistry("docker.io"))
            assertTrue(dockerCreds.matchesRegistry("registry-1.docker.io"))
            assertFalse(dockerCreds.matchesRegistry("ghcr.io"))
            assertFalse(dockerCreds.matchesRegistry("docker.m.daocloud.io"))

            // Foreign credentials must NOT be sent to ghcr.io / mirror token endpoint
            server.enqueue(MockResponse().setBody("""{"token":"anon-token"}"""))
            val token = auth.resolveAuthorization(
                registryBase = server.url("").toString().trimEnd('/'),
                registryHost = "docker.m.daocloud.io",
                repo = "library/ubuntu",
                client = OkHttpClient(),
                imageRef = "ubuntu:24.04",
                credentials = dockerCreds,
                knownTokenUrl = server.url("/token").toString(),
                knownService = "docker.m.daocloud.io",
            )
            assertEquals("Bearer anon-token", token)
            assertNull(server.takeRequest().getHeader("Authorization"))

            // Plaintext http:// Bearer realm must be rejected when allowInsecureHttpRealm = false
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setHeader("WWW-Authenticate", "Bearer realm=\"http://127.0.0.1:${server.port}/auth\",service=\"reg\""),
            )
            assertThrows(IllegalStateException::class.java) {
                auth.resolveAuthorization(
                    registryBase = server.url("").toString().trimEnd('/'),
                    registryHost = "127.0.0.1:${server.port}",
                    repo = "team/app",
                    client = OkHttpClient(),
                    imageRef = "team/app:latest",
                    credentials = null,
                    allowInsecureHttpRealm = false,
                )
            }
        }
    }
}
