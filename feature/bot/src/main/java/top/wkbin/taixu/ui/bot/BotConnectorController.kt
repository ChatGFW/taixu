package top.wkbin.taixu.ui.bot

import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.browser.HostActionPolicy
import top.wkbin.taixu.core.browser.HostActionPolicyPresets
import top.wkbin.taixu.core.database.McpOAuthCredentialRepository
import top.wkbin.taixu.core.database.McpServerRepository
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.McpAuthMode
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.McpTransportType
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotCapabilityPolicy
import top.wkbin.taixu.core.model.bot.BotSecretMeta
import top.wkbin.taixu.harness.bot.BotOrchestrator
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.mcp.oauth.McpOAuthCoordinator
import top.wkbin.taixu.harness.skill.PhoneSkillRecord
import top.wkbin.taixu.harness.skill.PhoneSkillStore

@Immutable
internal data class BotConnectorLiveStatus(
    val spec: BotConnectorSpec,
    val secretConfigured: Boolean,
    val mcpEnabled: Boolean,
    val oauthAuthorized: Boolean,
    val webLoggedIn: Boolean,
    val boundToCurrentBot: Boolean,
) {
    val isConnected: Boolean get() = secretConfigured || mcpEnabled || oauthAuthorized || webLoggedIn
}

@Immutable
internal data class BotConnectorsHubSnapshot(
    val items: List<BotConnectorLiveStatus> = emptyList(),
    val takeover: BrowserTakeoverUiState = BrowserTakeoverUiState(),
    val phoneSkills: List<PhoneSkillRecord> = emptyList(),
    val blockUnattendedNav: Boolean = false,
)

/**
 * 统一编排 Bot 应用连接器（API/MCP + OAuth 2.0 PKCE + 保险箱密钥）、网页登录态授权、单站 Cookie 清理、域名门禁与手机技能。
 */
class BotConnectorController(
    private val botRepository: PersonaBotRepository,
    private val orchestrator: BotOrchestrator,
    private val secretRepository: BotSecretRepository? = null,
    private val mcpServerRepository: McpServerRepository? = null,
    private val mcpOAuthCoordinator: McpOAuthCoordinator? = null,
    private val mcpOAuthCredentials: McpOAuthCredentialRepository? = null,
    private val residentMemory: BotResidentMemory? = null,
    private val phoneSkillStore: PhoneSkillStore? = null,
    val takeoverBus: BotBrowserTakeoverBus = BotBrowserTakeoverBus(),
) {
    internal fun observeHubSnapshot(targetBotId: String? = null): Flow<BotConnectorsHubSnapshot> {
        val botsFlow = botRepository.observeBots()
        val secretsFlow = secretRepository?.observeAll() ?: flowOf(emptyList<BotSecretMeta>())
        val mcpFlow = mcpServerRepository?.servers ?: flowOf(emptyList())
        val oauthFlow = mcpOAuthCredentials?.authorizedServerIds() ?: flowOf(emptySet())
        return combine(
            botsFlow,
            secretsFlow,
            mcpFlow,
            oauthFlow,
            takeoverBus.state,
        ) { bots, secrets, mcpServers, oauthIds, takeover ->
            val currentBot = targetBotId?.let { id -> bots.firstOrNull { it.id == id } }
            val secretNames = secrets.filter { meta ->
                currentBot == null ||
                    meta.scopeBotId == null ||
                    meta.scopeBotId == currentBot.id ||
                    meta.requestedByBotId == currentBot.id
            }.map { it.name.uppercase() }.toSet()
            val enabledMcpIds = mcpServers.filter { it.isEnabled }.map { it.id.lowercase() }.toSet()
            val oauthLower = oauthIds.map { it.lowercase() }.toSet()

            val items = BotConnectorCatalog.all.map { spec ->
                val hasSecret = spec.secretEnvKey?.uppercase()?.let { it in secretNames } == true
                val hasMcp = spec.id.lowercase() in enabledMcpIds
                val hasOAuth = spec.id.lowercase() in oauthLower
                val hasWeb = BotConnectorCatalog.hasWebCookie(spec.webLoginUrl)
                val bound = isConnectorAllowedForBot(currentBot, spec)
                BotConnectorLiveStatus(
                    spec = spec,
                    secretConfigured = hasSecret,
                    mcpEnabled = hasMcp,
                    oauthAuthorized = hasOAuth,
                    webLoggedIn = hasWeb,
                    boundToCurrentBot = bound,
                )
            }
            val skills = runCatching { phoneSkillStore?.listAll().orEmpty() }.getOrDefault(emptyList())
            val unattendedBlocked = HostActionPolicy.current().deny.isNotEmpty()
            BotConnectorsHubSnapshot(
                items = items,
                takeover = takeover,
                phoneSkills = skills,
                blockUnattendedNav = unattendedBlocked,
            )
        }
    }

    internal suspend fun connectApiOrMcp(
        spec: BotConnectorSpec,
        rawToken: String,
        customMcpUrl: String = "",
        bindBotId: String? = null,
        onlyThisBot: Boolean = false,
    ) {
        val cleanToken = rawToken.trim()
        val finalUrl = customMcpUrl.trim().ifBlank { spec.defaultMcpUrl }

        if (cleanToken.isNotEmpty() && spec.secretEnvKey != null) {
            secretRepository?.saveSecretValue(
                name = spec.secretEnvKey,
                rawValue = cleanToken,
                purpose = "${spec.name} 应用连接器访问凭据",
                scopeBotId = if (onlyThisBot) bindBotId else null,
            )
        }

        if (finalUrl.isNotBlank() && mcpServerRepository != null) {
            val headers = if (cleanToken.isNotEmpty()) {
                mapOf("Authorization" to "Bearer $cleanToken")
            } else {
                emptyMap()
            }
            mcpServerRepository.save(
                McpServerConfig(
                    id = spec.id,
                    name = spec.name,
                    description = spec.summary,
                    transportType = McpTransportType.SSE,
                    serverUrl = finalUrl,
                    headers = headers,
                    authMode = if (cleanToken.isNotEmpty()) McpAuthMode.STATIC_BEARER else McpAuthMode.NONE,
                    isEnabled = true,
                    isBuiltin = false,
                    userToggled = true,
                ),
            )
        }

        if (bindBotId != null) grantServerToBotIfRestricted(bindBotId, spec.id)
        invalidateContext(bindBotId)
    }

    /** 启动 RFC 9728 / 7591 标准 MCP OAuth 2.0 PKCE 授权并返回授权跳转 URL。 */
    internal suspend fun beginMcpOAuth(
        spec: BotConnectorSpec,
        customMcpUrl: String = "",
        bindBotId: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val coordinator = requireNotNull(mcpOAuthCoordinator) { "OAuth 协调器未就绪" }
            val finalUrl = customMcpUrl.trim().ifBlank { spec.defaultMcpUrl }
            require(finalUrl.startsWith("https://")) { "请填写 https:// 开头的远程 MCP 服务端点" }
            val config = McpServerConfig(
                id = spec.id,
                name = spec.name,
                description = spec.summary,
                transportType = McpTransportType.SSE,
                serverUrl = finalUrl,
                authMode = McpAuthMode.OAUTH,
                isEnabled = true,
                isBuiltin = false,
                userToggled = true,
            )
            mcpServerRepository?.save(config)
            if (bindBotId != null) grantServerToBotIfRestricted(bindBotId, spec.id)
            val authUrl = coordinator.begin(config)
            invalidateContext(bindBotId)
            authUrl
        }
    }

    internal suspend fun completeOAuthCallback(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val result = runCatching { mcpOAuthCoordinator?.callback(uri) }.getOrNull()
        val ok = result is McpOAuthCoordinator.CallbackResult.Authorized
        if (ok) invalidateContext(null)
        ok
    }

    internal suspend fun authorizeBrowserForBot(bindBotId: String?) {
        if (bindBotId != null) grantServerToBotIfRestricted(bindBotId, "browser")
        invalidateContext(bindBotId)
    }

    internal fun clearConnectorWebCookies(spec: BotConnectorSpec) {
        BotConnectorCatalog.clearSiteCookies(spec.webLoginUrl)
        invalidateContext(null)
    }

    internal fun setBlockUnattendedNav(enabled: Boolean) {
        val preset = if (enabled) HostActionPolicyPresets.BLOCK_UNATTENDED_NAV else HostActionPolicyPresets.DEFAULT
        HostActionPolicy.install(preset.document)
        takeoverBus.bumpCookieVersion()
    }

    internal suspend fun disconnect(spec: BotConnectorSpec) {
        spec.secretEnvKey?.let { key -> runCatching { secretRepository?.deleteSecret(key) } }
        runCatching { mcpOAuthCoordinator?.logout(spec.id) }
        runCatching { mcpServerRepository?.delete(spec.id) }
        invalidateContext(null)
    }

    internal fun acceptPhoneSkill(name: String) {
        runCatching { phoneSkillStore?.acceptDraft(name) }
        takeoverBus.bumpCookieVersion()
    }

    internal fun disablePhoneSkill(name: String) {
        runCatching { phoneSkillStore?.disable(name) }
        takeoverBus.bumpCookieVersion()
    }

    private fun invalidateContext(botId: String?) {
        if (botId != null) residentMemory?.invalidateBot(botId) else residentMemory?.invalidateAll()
        takeoverBus.bumpCookieVersion()
    }

    private suspend fun grantServerToBotIfRestricted(botId: String, serverId: String) {
        val bot = botRepository.getBot(botId) ?: return
        val allowed = bot.capabilityServerNames ?: return
        if (allowed.any { it.equals(serverId, ignoreCase = true) }) return
        orchestrator.updateBot(
            botId = bot.id,
            name = bot.name,
            role = bot.role,
            systemPrompt = bot.systemPrompt,
            modelId = bot.modelId,
            modelVariant = bot.modelVariant,
            allowModelSelection = bot.allowModelSelection,
            isMainBot = bot.isMainBot,
            avatarSeed = bot.avatarSeed,
            capabilityPolicy = BotCapabilityPolicy(
                servers = allowed + serverId,
                tools = bot.capabilityToolNames,
                expiresAt = bot.capabilityExpiresAt,
                catalogServers = bot.capabilityCatalogNames,
            ),
            isPrivate = bot.isPrivate,
            workspacePath = bot.workspacePath.orEmpty(),
            approvalMode = bot.approvalMode,
        )
    }

    private fun isConnectorAllowedForBot(bot: Bot?, spec: BotConnectorSpec): Boolean {
        if (bot == null) return true
        val allowed = bot.capabilityServerNames ?: return true
        return allowed.any {
            it.equals(spec.id, ignoreCase = true) ||
                (spec.webLoginUrl != null && it.equals("browser", ignoreCase = true))
        }
    }
}
