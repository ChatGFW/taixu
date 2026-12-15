package top.wkbin.taixu.harness.mcp

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.core.database.McpServerDao
import top.wkbin.taixu.core.database.McpServerEntity
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.datastore.McpClientPreferences
import top.wkbin.taixu.core.datastore.RemoteServerRepository
import top.wkbin.taixu.core.datastore.SettingsDataStore
import top.wkbin.taixu.core.model.McpServerAdvancedConfig
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.McpToolLoadingMode
import top.wkbin.taixu.core.model.RemoteServer
import top.wkbin.taixu.core.security.SecretManager
import top.wkbin.taixu.harness.events.AgentEventLogger
import top.wkbin.taixu.runtime.LinuxRuntime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpAdvancedPolicyRuntimeTest {
    @Test
    fun `policy helpers resolve unset defaults, clamped timeouts, cooldowns, and lazy gating`() {
        val unset = McpServerAdvancedConfig()
        assertEquals(8_000L, effectiveMcpConnectTimeoutMs(unset, 8_000L))
        assertEquals(120_000L, effectiveMcpCallTimeoutMs(unset, 120_000L))
        assertEquals(180_000L, effectiveMcpTransportCooldownMs(unset, 180_000L))
        assertEquals(30_000L, effectiveMcpDiscoveryCooldownMs(unset, 1))
        assertFalse(shouldSkipEagerMcpDiscovery(unset, hasFreshCache = false))

        val custom = McpServerAdvancedConfig(
            toolLoadingMode = McpToolLoadingMode.LAZY,
            connectTimeoutSec = 1,
            callTimeoutSec = 9999,
            maxReconnectAttempts = 2,
            reconnectDelaySec = 7,
        )
        assertEquals(3_000L, effectiveMcpConnectTimeoutMs(custom, 8_000L))
        assertEquals(600_000L, effectiveMcpCallTimeoutMs(custom, 120_000L))
        assertEquals(7_000L, effectiveMcpTransportCooldownMs(custom, 180_000L))
        assertEquals(7_000L, effectiveMcpDiscoveryCooldownMs(custom, 1))
        assertEquals(14_000L, effectiveMcpDiscoveryCooldownMs(custom, 2))
        assertTrue(shouldSkipEagerMcpDiscovery(custom, hasFreshCache = false))
        assertFalse(shouldSkipEagerMcpDiscovery(custom, hasFreshCache = true))
    }

    @Test
    fun `executeMcpWithReconnectRetries honors explicit retries and rethrows cancellation`() = runBlocking {
        val delays = mutableListOf<Long>()
        var attempts = 0
        val value = executeMcpWithReconnectRetries(
            config = McpServerAdvancedConfig(maxReconnectAttempts = 2, reconnectDelaySec = 4),
            delayFn = { delays += it },
        ) {
            attempts++
            if (attempts < 3) error("transient-$attempts")
            "ok"
        }
        assertEquals("ok", value)
        assertEquals(3, attempts)
        assertEquals(listOf(4_000L, 4_000L), delays)

        var cancelledCaught = false
        try {
            executeMcpWithReconnectRetries(
                config = McpServerAdvancedConfig(maxReconnectAttempts = 3, reconnectDelaySec = 2),
                delayFn = { delays += it },
            ) {
                throw CancellationException("aborted")
            }
        } catch (_: CancellationException) {
            cancelledCaught = true
        }
        assertTrue(cancelledCaught)
        assertEquals(2, delays.size)
    }

    @Test
    fun `McpManager skips LAZY discovery at startup, discovers on demand, and retries transient failures`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clientPrefs = McpClientPreferences(context)
        try {
            clientPrefs.setAdvancedConfig(
                "srv-lazy",
                McpServerAdvancedConfig(
                    toolLoadingMode = McpToolLoadingMode.LAZY,
                    maxReconnectAttempts = 2,
                    reconnectDelaySec = 2,
                ),
            )

            val entity = McpServerEntity("srv-lazy", "LazySrv", "", "STDIO", "mcp", "", "", "", isEnabled = true, isBuiltin = false)
            val dao = Proxy.newProxyInstance(McpServerDao::class.java.classLoader, arrayOf(McpServerDao::class.java)) { _, method, _ ->
                check(method.name == "observeAll")
                flowOf(listOf(entity))
            } as McpServerDao
            val runtime = Proxy.newProxyInstance(LinuxRuntime::class.java.classLoader, arrayOf(LinuxRuntime::class.java)) { _, method, _ ->
                error("unexpected local RootFS access: ${method.name}")
            } as LinuxRuntime
            val profile = RemoteServer("ssh-host", "Host", "host.example", username = "agent", workspace = "/srv")
            val activeId = MutableStateFlow<String?>(profile.id)
            val profiles = MutableStateFlow(listOf(profile))
            val remoteServers = Proxy.newProxyInstance(RemoteServerRepository::class.java.classLoader, arrayOf(RemoteServerRepository::class.java)) { _, method, _ ->
                when (method.name) {
                    "getActiveId" -> activeId
                    "getServers" -> profiles
                    else -> error("unexpected repository call: ${method.name}")
                }
            } as RemoteServerRepository

            val json = Json { ignoreUnknownKeys = true }
            var listAttempts = 0
            val factory = object : McpStdioChannelFactory {
                override suspend fun open(server: McpServerConfig): McpStdioChannel = object : McpStdioChannel {
                    override val incoming = Channel<String>(Channel.UNLIMITED)
                    override var isAlive = true
                    override suspend fun close() {
                        isAlive = false
                        incoming.close()
                    }
                    override suspend fun writeLine(line: String) {
                        val request = json.parseToJsonElement(line).jsonObject
                        val id = request["id"] ?: return
                        val method = request["method"]?.jsonPrimitive?.content
                        if (method == "tools/list") {
                            listAttempts++
                            if (listAttempts < 3) {
                                incoming.send("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32000,"message":"warming up"}}""")
                                return
                            }
                            incoming.send("""{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"lazy_ping","inputSchema":{"type":"object"}}]}}""")
                        } else {
                            incoming.send("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26","capabilities":{}}}""")
                        }
                    }
                }
            }
            val logger = AppLogger(context, SensitiveDataRedactor { it })
            val preferences = AgentPreferences(SettingsDataStore(context, SecretManager()))
            val stdio = McpStdioTransport(json, McpCommandBuilder(), factory, StandaloneMcpScope(remoteServers))
            val manager = McpManager(
                repository = McpServerRepository(dao, SecretManager()),
                stdio = stdio,
                http = McpHttpTransport(OkHttpClient(), json, logger),
                commandBuilder = McpCommandBuilder(),
                linuxRuntime = runtime,
                logger = logger,
                agentEventLogger = AgentEventLogger(preferences, logger),
                remoteServers = remoteServers,
                clientPrefs = clientPrefs,
            )
            val recordedRetryDelays = mutableListOf<Long>()
            manager.retryDelayOverride = { recordedRetryDelays += it }

            // 1. LAZY server is NOT eagerly discovered on startup
            assertTrue(manager.getActiveMcpTools().isEmpty())
            assertEquals(0, listAttempts)

            // 2. Explicit demand triggers discovery and retries transient errors twice (2_000ms each)
            val discovered = manager.discoverServerTools("srv-lazy")
            assertEquals(listOf("lazy_ping"), discovered.map { it.name })
            assertEquals(3, listAttempts)
            assertEquals(listOf(2_000L, 2_000L), recordedRetryDelays)

            // 3. Once fresh cache is warm, getActiveMcpTools returns cached tools without reopening
            assertEquals(listOf("lazy_ping"), manager.getActiveMcpTools().map { it.name })
            assertEquals(3, listAttempts)
        } finally {
            clientPrefs.setAdvancedConfig("srv-lazy", McpServerAdvancedConfig())
        }
    }
}
