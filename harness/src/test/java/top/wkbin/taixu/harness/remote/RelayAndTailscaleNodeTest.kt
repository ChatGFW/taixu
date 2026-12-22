package top.wkbin.taixu.harness.remote

import java.io.File
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayAndTailscaleNodeTest {

    @Test
    fun `relayGatewayApi validates origin pairs and unpairs`() = runBlocking {
        var threwPlaintext = false
        try {
            RelayGatewayApi.parseOrigin("http://public.example.com")
        } catch (_: IllegalArgumentException) {
            threwPlaintext = true
        }
        assertTrue(threwPlaintext)

        val server = MockWebServer()
        server.start()
        try {
            val origin = RelayGatewayApi.parseOrigin(
                server.url("/").newBuilder().host("127.0.0.1").build().toString(),
                allowLoopbackHttp = true,
            )
            val api = RelayGatewayApi(origin, OkHttpClient())
            val token = "a".repeat(43)
            val mcpUrl = origin.newBuilder().encodedPath("/mcp").build().toString()
            server.enqueue(MockResponse().setBody("""{"deviceToken":"$token","mcpUrl":"$mcpUrl"}"""))

            val pairing = api.pair("12345678")
            assertEquals(token, pairing.deviceToken)

            server.enqueue(MockResponse().setResponseCode(401))
            api.unpair(token) // 401 treated as already revoked

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_pairing_code"}"""))
            var unauthorized = false
            try {
                api.pair("wrongcode")
            } catch (e: RelayGatewayApi.Failure) {
                unauthorized = e.unauthorized
            }
            assertTrue(unauthorized)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `relayTunnelClient forwards mcp request and rejects duplicate frame id`(): Unit = runBlocking {
        val server = MockWebServer()
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val receivedFrame = CompletableDeferred<RelayFrame>()
        val closedCode = CompletableDeferred<Int>()

        server.enqueue(
            MockResponse()
                .setHeader("Sec-WebSocket-Protocol", RelayTunnelClient.PROTOCOL_V3)
                .withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val req = RelayFrame(
                            type = "request",
                            id = "req_id_1234567890",
                            method = "POST",
                            path = "/mcp",
                            headers = mapOf(
                                "content-type" to "application/json",
                                top.wkbin.taixu.core.browser.ActionPolicyInitiator.HEADER.lowercase() to "person",
                            ),
                            body = Base64.getEncoder().encodeToString("""{"ping":true}""".toByteArray()),
                            client = "203.0.113.5",
                        )
                        val jsonText = Json.encodeToString(RelayFrame.serializer(), req)
                        webSocket.send(jsonText)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val resp = Json.decodeFromString(RelayFrame.serializer(), text)
                        receivedFrame.complete(resp)
                        // Re-send same ID to verify protocol violation close (1008)
                        val dup = RelayFrame(
                            type = "request",
                            id = "req_id_1234567890",
                            method = "POST",
                            path = "/mcp",
                            body = "",
                        )
                        webSocket.send(Json.encodeToString(RelayFrame.serializer(), dup))
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        closedCode.complete(code)
                        webSocket.close(code, null)
                    }
                }),
        )

        val client = RelayTunnelClient(
            scope = scope,
            handle = { req ->
                assertEquals("relay|203.0.113.5", req.source)
                assertEquals("person", req.header(top.wkbin.taixu.core.browser.ActionPolicyInitiator.HEADER))
                RemoteHttpResponse.json(200, """{"ok":true}""", extraHeaders = mapOf("X-Frame-Options" to "DENY"))
            },
            allowLoopbackHttp = true,
            reconnectDelay = { kotlinx.coroutines.delay(60_000L) },
        )
        try {
            val origin = server.url("/").newBuilder().host("127.0.0.1").build().toString()
            client.start(RelayPairing(origin, "t".repeat(43)))
            val resp = withTimeout(5_000L) { receivedFrame.await() }
            assertEquals("response", resp.type)
            assertEquals(200, resp.status)
            assertEquals("DENY", resp.headers["x-frame-options"])
            assertEquals("""{"ok":true}""", String(Base64.getDecoder().decode(resp.body), Charsets.UTF_8))
            assertEquals(1008, withTimeout(5_000L) { closedCode.await() })
            withTimeout(5_000L) {
                client.state.first { it == RelayConnectionState.UNAUTHORIZED }
            }
        } finally {
            client.stop()
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun `tailscaleFunnelNode enforces ingress secret strips headers and parses events`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var capturedSource = ""
        var leakedSecretHeader: String? = null
        val node = TailscaleFunnelNode(
            binary = File("/nonexistent/libtaixuts.so"),
            stateDir = File("/nonexistent/state"),
            scope = scope,
            handler = { req ->
                capturedSource = req.source
                leakedSecretHeader = req.header(TailscaleFunnelNode.HEADER_SECRET)
                RemoteHttpResponse.json(200, """{"ok":true}""")
            },
        )
        try {
            // Missing or wrong secret → 403
            assertEquals(403, node.handleIngress(RemoteHttpRequest("POST", "/mcp")).status)
            assertEquals(
                403,
                node.handleIngress(
                    RemoteHttpRequest("POST", "/mcp", headers = mapOf(TailscaleFunnelNode.HEADER_SECRET to "bad")),
                ).status,
            )

            // Valid secret → forwarded with internal headers stripped
            val ok = node.handleIngress(
                RemoteHttpRequest(
                    "POST",
                    "/mcp",
                    headers = mapOf(
                        TailscaleFunnelNode.HEADER_SECRET to node.secretForTest(),
                        TailscaleFunnelNode.HEADER_CALLER to "198.51.100.7",
                    ),
                ),
            )
            assertEquals(200, ok.status)
            assertEquals("tailscale|198.51.100.7", capturedSource)
            assertNull(leakedSecretHeader)

            // Event parsing
            assertEquals(
                TailscaleNodeState.Login("https://login.tailscale.com/a"),
                TailscaleFunnelNode.parseEventLine("""{"state":"login","url":"https://login.tailscale.com/a"}"""),
            )
            assertEquals(
                TailscaleNodeState.Ready("https://phone.ts.net", "alice@example.com"),
                TailscaleFunnelNode.parseEventLine("""{"state":"ready","url":"https://phone.ts.net/","user":"alice@example.com"}"""),
            )
            assertEquals(TailscaleNodeState.Off, TailscaleFunnelNode.parseEventLine("""{"state":"loggedOut"}"""))
            assertEquals(
                TailscaleNodeState.Failed("boom"),
                TailscaleFunnelNode.parseEventLine("""{"state":"error","message":"boom"}"""),
            )
            assertNull(TailscaleFunnelNode.parseEventLine("not-json"))

            // NDJSON injection resistance: newlines cannot inject sibling control commands.
            val injected = TailscaleFunnelNode.encodeNetCommand("{\"a\":1}\n{\"logout\":true}")
            assertTrue('\n' !in injected && '\r' !in injected)
            val initCmd = TailscaleFunnelNode.encodeInitCommand("sec-123", "{\"ok\":true}")
            assertTrue('\n' !in initCmd && initCmd.contains("\"secret\":\"sec-123\""))

            // RemoteGatewayRouter must force HANDOFF regardless of client-supplied initiator kind (person/system/workflow).
            var capturedInitiator = ""
            val router = RemoteGatewayRouter(null, { "tok" }) { _, kind -> capturedInitiator = kind; "{}" }
            for (claimed in listOf("person", "system", "workflow", "schedule")) {
                val r = router.route(
                    RemoteHttpRequest(
                        method = "POST", path = "/mcp",
                        headers = mapOf("Authorization" to "Bearer tok", top.wkbin.taixu.core.browser.ActionPolicyInitiator.HEADER to claimed),
                        body = "{}".toByteArray(),
                    ),
                )
                assertEquals(200, r.status)
                assertEquals(top.wkbin.taixu.core.browser.ActionPolicyInitiator.HANDOFF, capturedInitiator)
            }

            // Invalid Tailscale hostname rejected at construction.
            var badHost = false
            try { TailscaleFunnelNode(File("/x"), File("/y"), scope, { RemoteHttpResponse.empty(200) }, hostname = "bad host!") } catch (_: IllegalArgumentException) { badHost = true }
            assertTrue(badHost)
        } finally {
            node.stop()
            scope.cancel()
        }
    }
}
