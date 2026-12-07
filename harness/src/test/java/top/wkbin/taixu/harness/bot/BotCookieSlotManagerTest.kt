package top.wkbin.taixu.harness.bot

import java.lang.reflect.Proxy
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.Bot

class BotCookieSlotManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeCookieJar : BrowserCookieJarPort {
        val store = LinkedHashMap<String, LinkedHashMap<String, String>>()

        override fun readCookie(origin: String): String? {
            val map = store[origin] ?: return null
            if (map.isEmpty()) return null
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        override fun writeCookie(origin: String, setCookieLine: String) {
            val nv = setCookieLine.substringBefore(';').trim()
            val name = nv.substringBefore('=').trim()
            val value = nv.substringAfter('=', "").trim()
            if (name.isEmpty()) return
            val map = store.getOrPut(origin) { LinkedHashMap() }
            map[name] = value
        }

        override fun clearAll() {
            store.clear()
        }

        override fun flush() = Unit
    }

    private object TestXorCipher : SlotCipherPort {
        override fun encrypt(plain: String): String =
            "ENC:" + Base64.getEncoder().encodeToString(plain.reversed().toByteArray(Charsets.UTF_8))

        override fun decrypt(cipher: String): String? {
            if (!cipher.startsWith("ENC:")) return null
            val decoded = Base64.getDecoder().decode(cipher.removePrefix("ENC:"))
            return String(decoded, Charsets.UTF_8).reversed()
        }
    }

    private fun fakeBotRepo(bots: List<Bot>): PersonaBotRepository {
        val byId = bots.associateBy { it.id }
        val bySession = bots.associateBy { it.sessionId }
        return Proxy.newProxyInstance(
            PersonaBotRepository::class.java.classLoader,
            arrayOf(PersonaBotRepository::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getBotBySessionId" -> bySession[args?.get(0) as? String]
                "getBot" -> byId[args?.get(0) as? String]
                "listBots" -> bots
                else -> error("Unexpected repo call: ${method.name}")
            }
        } as PersonaBotRepository
    }

    private fun sampleBot(id: String, sessionId: String, isPrivate: Boolean = false) = Bot(
        id = id,
        name = id,
        role = "tester",
        systemPrompt = "prompt",
        avatarSeed = id,
        modelId = null,
        providerId = null,
        sessionId = sessionId,
        isMainBot = id == "chief",
        colorHex = "#3D5AFE",
        createdAt = 1L,
        updatedAt = 1L,
        isPrivate = isPrivate,
    )

    @Test
    fun `isolated and private bots do not read or overwrite shared cookies and survive encrypted reload`() = runBlocking {
        val dir = tempFolder.newFolder()
        val jar = FakeCookieJar()
        val chief = sampleBot("chief", "s-chief", isPrivate = false)
        val altBot = sampleBot("alt", "s-alt", isPrivate = false)
        val privBot = sampleBot("priv", "s-priv", isPrivate = true)
        val repo = fakeBotRepo(listOf(chief, altBot, privBot))

        // Seed shared user login on GitHub & custom intranet host
        jar.writeCookie("https://github.com", "user_session=main_account")
        val manager = BotCookieSlotManager(dir, repo, null, TestXorCipher, jar)
        manager.setBotIsolated("alt", true)

        // Alt bot executes browser tool: cannot see main_account, logs into second_account
        manager.withSessionBrowserSlot(
            sessionId = "s-alt",
            serverId = "browser",
            callArgs = buildJsonObject { put("url", "https://intranet.example.org/dashboard") },
        ) {
            assertNull(jar.readCookie("https://github.com"))
            jar.writeCookie("https://github.com", "user_session=alt_account")
            jar.writeCookie("https://intranet.example.org", "intra_sid=alt_intra")
        }
        assertEquals(2, manager.slotDomainCount("alt"))

        // Private bot is automatically isolated even without explicit toggle
        manager.withSessionBrowserSlot("s-priv", "browser") {
            assertNull(jar.readCookie("https://github.com"))
            jar.writeCookie("https://github.com", "user_session=priv_account")
        }

        // Chief bot (shared mode) still sees main_account intact!
        manager.withSessionBrowserSlot("s-chief", "browser") {
            assertEquals("user_session=main_account", jar.readCookie("https://github.com"))
            assertNull(jar.readCookie("https://intranet.example.org"))
        }

        // Verify disk file is encrypted (never contains plaintext cookie value)
        val rawVault = dir.resolve("bot_cookie_slots.enc").readText()
        assertFalse(rawVault.contains("main_account"))
        assertFalse(rawVault.contains("alt_account"))
        assertTrue(rawVault.startsWith("ENC:"))

        // Reload a fresh manager instance and verify alt_account & custom origin restore cleanly
        val reloaded = BotCookieSlotManager(dir, repo, null, TestXorCipher, jar)
        assertTrue(reloaded.isBotIsolated("alt"))
        reloaded.withSessionBrowserSlot("s-alt", "browser") {
            assertEquals("user_session=alt_account", jar.readCookie("https://github.com"))
            assertEquals("intra_sid=alt_intra", jar.readCookie("https://intranet.example.org"))
        }

        // Deleting alt bot wipes its slot and restores shared pool
        reloaded.deleteBotSlot("alt")
        assertFalse(reloaded.isBotIsolated("alt"))
        assertEquals(0, reloaded.slotDomainCount("alt"))
        assertEquals("user_session=main_account", jar.readCookie("https://github.com"))
    }
}
