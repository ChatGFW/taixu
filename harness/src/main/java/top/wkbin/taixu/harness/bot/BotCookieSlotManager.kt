package top.wkbin.taixu.harness.bot

import android.net.Uri
import android.webkit.CookieManager
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.database.repository.BotAssignmentRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.security.SecretManager

interface BrowserCookieJarPort {
    fun readCookie(origin: String): String?
    fun writeCookie(origin: String, setCookieLine: String)
    fun clearAll()
    fun flush()
}

object AndroidWebViewCookieJar : BrowserCookieJarPort {
    override fun readCookie(origin: String): String? =
        runCatching { CookieManager.getInstance().getCookie(origin) }.getOrNull()

    override fun writeCookie(origin: String, setCookieLine: String) {
        runCatching { CookieManager.getInstance().setCookie(origin, setCookieLine) }
    }

    override fun clearAll() {
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
    }

    override fun flush() {
        runCatching { CookieManager.getInstance().flush() }
    }
}

interface SlotCipherPort {
    fun encrypt(plain: String): String
    fun decrypt(cipher: String): String?
}

class SecretManagerSlotCipher(private val secretManager: SecretManager) : SlotCipherPort {
    override fun encrypt(plain: String): String = secretManager.encrypt(plain)
    override fun decrypt(cipher: String): String? = secretManager.decrypt(cipher)
}

/**
 * 按 Bot 隔离的网页账号 Cookie 槽位管理器（P2-1）：
 * - 默认 Bot 共用 `__shared__` 全局网页登录态；
 * - 开启独立槽位（或开启隐私隔离 `isPrivate`）的 Bot 拥有各自加密存储的独立 Cookie 槽位 `bot:<botId>`；
 * - 在浏览器 MCP 工具调用与人工接管弹窗生命周期内通过协程互斥锁原子切换 WebView Cookie 快照，
 *   防止不可信/副账号 Bot 借用主账号 Cookie，并支持同一站点多 Bot 登录不同账号。
 */
class BotCookieSlotManager(
    filesDir: File,
    private val botRepository: PersonaBotRepository,
    private val assignmentRepository: BotAssignmentRepository? = null,
    private val cipher: SlotCipherPort,
    private val cookieJar: BrowserCookieJarPort = AndroidWebViewCookieJar,
) {
    private val vaultFile = File(filesDir, "bot_cookie_slots.enc")
    private val slotMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private var state: PersistedCookieSlots = loadFromDisk()
    private val _isolatedBotIds = MutableStateFlow(state.isolatedBotIds)
    val isolatedBotIds: StateFlow<Set<String>> = _isolatedBotIds.asStateFlow()

    fun isBotIsolated(botId: String?): Boolean =
        botId != null && botId in _isolatedBotIds.value

    fun slotDomainCount(botId: String): Int =
        state.slots[botOwnerKey(botId)]?.count { it.value.isNotBlank() } ?: 0

    suspend fun setBotIsolated(botId: String, isolated: Boolean) = slotMutex.withLock {
        val nextIds = if (isolated) state.isolatedBotIds + botId else state.isolatedBotIds - botId
        state = state.copy(isolatedBotIds = nextIds)
        _isolatedBotIds.value = nextIds
        persistLocked()
    }

    suspend fun clearBotSlot(botId: String) = slotMutex.withLock {
        val owner = botOwnerKey(botId)
        val nextSlots = state.slots - owner
        if (state.activeOwner == owner) {
            cookieJar.clearAll()
            cookieJar.flush()
        }
        state = state.copy(slots = nextSlots)
        persistLocked()
    }

    suspend fun deleteBotSlot(botId: String) = slotMutex.withLock {
        val owner = botOwnerKey(botId)
        if (state.activeOwner == owner) {
            cookieJar.clearAll()
            restoreOwnerLocked(SHARED_OWNER)
            state = state.copy(activeOwner = SHARED_OWNER)
        }
        val nextIds = state.isolatedBotIds - botId
        state = state.copy(
            isolatedBotIds = nextIds,
            slots = state.slots - owner,
        )
        _isolatedBotIds.value = nextIds
        persistLocked()
    }

    suspend fun <T> withSessionBrowserSlot(
        sessionId: String,
        serverId: String,
        callArgs: kotlinx.serialization.json.JsonObject? = null,
        block: suspend () -> T,
    ): T {
        if (!serverId.lowercase().contains("browser")) return block()
        val bot = botRepository.getBotBySessionId(sessionId)
            ?: assignmentRepository?.assignmentForSession(sessionId)?.let { botRepository.getBot(it.botId) }
        val targetOwner = if (bot != null && (bot.isPrivate || bot.id in _isolatedBotIds.value)) {
            botOwnerKey(bot.id)
        } else {
            SHARED_OWNER
        }
        val targetUrl = callArgs?.let { args ->
            args["url"]?.jsonPrimitive?.contentOrNull
                ?: args["target_url"]?.jsonPrimitive?.contentOrNull
        }
        return slotMutex.withLock {
            trackOriginLocked(targetUrl)
            switchOwnerLocked(targetOwner)
            try {
                block()
            } finally {
                snapshotActiveLocked()
                persistLocked()
            }
        }
    }

    suspend fun enterUiTakeover(botId: String?, initialUrl: String?) = slotMutex.withLock {
        trackOriginLocked(initialUrl)
        val bot = botId?.let { botRepository.getBot(it) }
        val targetOwner = if (bot != null && (bot.isPrivate || bot.id in _isolatedBotIds.value)) {
            botOwnerKey(bot.id)
        } else {
            SHARED_OWNER
        }
        switchOwnerLocked(targetOwner)
        persistLocked()
    }

    suspend fun recordUiPageVisited(visitedUrl: String?) = slotMutex.withLock {
        trackOriginLocked(visitedUrl)
        snapshotActiveLocked()
        persistLocked()
    }

    suspend fun exitUiTakeover() = slotMutex.withLock {
        snapshotActiveLocked()
        if (state.activeOwner != SHARED_OWNER) {
            switchOwnerLocked(SHARED_OWNER)
        }
        persistLocked()
    }

    private fun switchOwnerLocked(targetOwner: String) {
        if (state.activeOwner == targetOwner) return
        snapshotActiveLocked()
        cookieJar.clearAll()
        restoreOwnerLocked(targetOwner)
        cookieJar.flush()
        state = state.copy(activeOwner = targetOwner)
    }

    private fun snapshotActiveLocked() {
        val origins = DEFAULT_TRACKED_ORIGINS + state.trackedOrigins
        val captured = buildMap {
            origins.forEach { origin ->
                val raw = cookieJar.readCookie(origin)?.trim().orEmpty()
                if (raw.isNotEmpty() && raw.contains('=')) {
                    put(origin, raw)
                }
            }
        }
        state = state.copy(slots = state.slots + (state.activeOwner to captured))
    }

    private fun restoreOwnerLocked(owner: String) {
        val saved = state.slots[owner].orEmpty()
        saved.forEach { (origin, cookieHeader) ->
            cookieHeader.split(';').forEach { pair ->
                val clean = pair.trim()
                if (clean.contains('=') && !clean.substringBefore('=').isBlank()) {
                    cookieJar.writeCookie(origin, "$clean; Path=/")
                }
            }
        }
    }

    private fun trackOriginLocked(rawUrl: String?) {
        val origin = normalizeOrigin(rawUrl) ?: return
        if (origin !in DEFAULT_TRACKED_ORIGINS && origin !in state.trackedOrigins) {
            val next = (state.trackedOrigins + origin).toList().takeLast(MAX_CUSTOM_ORIGINS).toSet()
            state = state.copy(trackedOrigins = next)
        }
    }

    private fun loadFromDisk(): PersistedCookieSlots = runCatching {
        if (!vaultFile.exists()) return PersistedCookieSlots()
        val encrypted = vaultFile.readText(Charsets.UTF_8).trim()
        if (encrypted.isEmpty()) return PersistedCookieSlots()
        val plain = cipher.decrypt(encrypted) ?: return PersistedCookieSlots()
        json.decodeFromString(PersistedCookieSlots.serializer(), plain)
    }.getOrDefault(PersistedCookieSlots())

    private fun persistLocked() {
        runCatching {
            val plain = json.encodeToString(PersistedCookieSlots.serializer(), state)
            val encrypted = cipher.encrypt(plain)
            vaultFile.parentFile?.mkdirs()
            vaultFile.writeText(encrypted, Charsets.UTF_8)
        }
    }

    companion object {
        const val SHARED_OWNER = "__shared__"
        private const val MAX_CUSTOM_ORIGINS = 64

        internal fun botOwnerKey(botId: String): String = "bot:$botId"

        internal fun normalizeOrigin(rawUrl: String?): String? {
            val clean = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching {
                val uri = java.net.URI(clean)
                val scheme = uri.scheme?.lowercase() ?: return null
                if (scheme != "http" && scheme != "https") return null
                val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
                val portSuffix = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
                "$scheme://$host$portSuffix"
            }.getOrElse {
                runCatching {
                    val parsed = Uri.parse(clean)
                    val scheme = parsed.scheme?.lowercase() ?: return@runCatching null
                    val host = parsed.host?.lowercase() ?: return@runCatching null
                    "$scheme://$host"
                }.getOrNull()
            }
        }

        private val DEFAULT_TRACKED_ORIGINS = setOf(
            "https://github.com",
            "https://www.notion.so",
            "https://accounts.google.com",
            "https://drive.google.com",
            "https://mail.google.com",
            "https://calendar.google.com",
            "https://docs.google.com",
            "https://id.atlassian.com",
            "https://outlook.live.com",
            "https://slack.com",
            "https://x.com",
            "https://teams.microsoft.com",
            "https://linear.app",
            "https://www.figma.com",
            "https://www.xiaohongshu.com",
            "https://www.zhihu.com",
            "https://www.bilibili.com",
        )
    }
}

@Serializable
private data class PersistedCookieSlots(
    val activeOwner: String = BotCookieSlotManager.SHARED_OWNER,
    val isolatedBotIds: Set<String> = emptySet(),
    val trackedOrigins: Set<String> = emptySet(),
    val slots: Map<String, Map<String, String>> = emptyMap(),
)
