package top.wkbin.taixu.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.common.logging.StreamingSecretLineRedactor

class SecretRedactorTest {
    private val redactor = SecretRedactor()

    @Test
    fun `redacts escaped commands config prefixes and repeated secrets`() {
        val secret = "synthetic-test-credential"
        for (entry in listOf(
            """Args={"command":"password = \"$secret\"\nprint('$secret')"}""",
            """mail_smtp_pass: "$secret"""",
            "mail_smtp_pass: $secret",
            """--auth-password "$secret"""",
            """{"mail_smtp_pass":"$secret"}""",
        )) {
            assertFalse(redactor.redact(entry).contains(secret))
        }
    }

    @Test
    fun `redacts openai api key`() {
        val out = redactor.redact("config OPENAI_API_KEY=sk-abcdefghijklmnopqrstuvwxyz123 rest")
        assertFalse(out.contains("sk-abcdefghijklmnopqrstuvwxyz123"))
        assertTrue(out.contains("[REDACTED]"))
    }

    @Test
    fun `leaves normal text intact`() {
        val out = redactor.redact("installed node v22.22.3")
        assertEqualsIgnoreCase("installed node v22.22.3", out)
    }

    @Test
    fun `masks configured environment secret`() {
        val out = redactor.redact("value=ghp_1234567890abcdef", listOf("ghp_1234567890abcdef"))
        assertFalse(out.contains("ghp_1234567890abcdef"))
        assertTrue(out.contains("gh") && out.contains("ef"))
    }

    @Test
    fun `privacy mode can be disabled`() {
        val secret = "local-development-secret"
        val out = redactor.redact(secret, listOf(secret), privacyMode = false)
        assertTrue(out.contains(secret))
    }

    @Test
    fun `redacts passwords in json and embedded scripts`() {
        val jsonSecret = "json-secret-value"
        val scriptSecret = "script-secret-value"
        val out = redactor.redact(
            """Args={"password":"$jsonSecret","expression":"pwd.value = '$scriptSecret'"}""",
        )

        assertFalse(out.contains(jsonSecret))
        assertFalse(out.contains(scriptSecret))
        assertTrue(out.contains("[REDACTED]"))
    }

    @Test
    fun `redacts mainland phone identifiers from agent logs`() {
        val out = redactor.redact("acct.value = '13812345678'")

        assertFalse(out.contains("13812345678"))
        assertTrue(out.contains("[PHONE_REDACTED]"))
    }

    @Test
    fun `redacts pem keys url passwords ecosystem tokens jwts and basic auth`() {
        val pem = """
            before
            -----BEGIN OPENSSH PRIVATE KEY-----
            b3BlbnNzaC1rZXktdjEAAAAABG5vbmU=
            secret-key-body-line-2
            -----END OPENSSH PRIVATE KEY-----
            after
        """.trimIndent()
        val pemOut = redactor.redact(pem)
        assertTrue(pemOut.contains("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(pemOut.contains("-----END OPENSSH PRIVATE KEY-----"))
        assertFalse(pemOut.contains("b3BlbnNzaC1rZXktdjE"))
        assertFalse(pemOut.contains("secret-key-body-line-2"))

        val ghToken = "ghp_" + "a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r8"
        val awsKey = "AKIA" + "IOSFODNN7EXAMPLE"
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        val combined = "git clone https://oauth2:$ghToken@github.com/org/repo.git && aws=$awsKey && Authorization: Basic dXNlcjpzZWNyZXQ= && jwt=$jwt"
        val out = redactor.redact(combined)
        assertFalse(out.contains(ghToken))
        assertFalse(out.contains(awsKey))
        assertFalse(out.contains("dXNlcjpzZWNyZXQ="))
        assertFalse(out.contains("dozjgNryP4J3jVmNHl0w5N"))
        assertTrue(out.contains("Basic [REDACTED]"))
        assertTrue(out.contains("https://oauth2:[REDACTED]@github.com/org/repo.git"))
    }

    @Test
    fun `streaming line redactor strips ansi masks multiline pem and resets after bound`() {
        val streamer = StreamingSecretLineRedactor(redactor)
        assertEquals("-----BEGIN RSA PRIVATE KEY-----", streamer.redactLine("\u001B[31m-----BEGIN RSA PRIVATE KEY-----\u001B[0m"))
        assertEquals("[REDACTED]", streamer.redactLine("MIIEowIBAAKCAQEAsecretline1"))
        assertEquals("[REDACTED]", streamer.redactLine("secretline2"))
        assertEquals("[REDACTED]-----END RSA PRIVATE KEY-----", streamer.redactLine("tail-----END RSA PRIVATE KEY-----"))
        assertEquals("status ok", streamer.redactLine("\u001B[32mstatus ok\u001B[0m"))

        val bounded = StreamingSecretLineRedactor(redactor)
        bounded.redactLine("-----BEGIN PRIVATE KEY-----")
        repeat(128) { bounded.redactLine("keyline-$it") }
        assertEquals("normal diagnostic after malformed pem", bounded.redactLine("normal diagnostic after malformed pem"))
    }

    private fun assertEqualsIgnoreCase(a: String, b: String) {
        assertTrue(a.equals(b, ignoreCase = true))
    }
}
