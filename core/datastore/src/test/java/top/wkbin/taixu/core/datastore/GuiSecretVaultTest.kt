package top.wkbin.taixu.core.datastore

import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuiSecretVaultTest {
    @Test
    fun `encrypts secrets at rest and reloads metadata without exposing plaintext`() = runBlocking {
        val dir = Files.createTempDirectory("gui-vault-test").toFile()
        try {
            val backingFile = File(dir, "gui-secrets.enc")
            val encrypt: (String) -> String = { raw -> "ENC:" + Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8)) }
            val decrypt: (String) -> String? = { enc ->
                enc.takeIf { it.startsWith("ENC:") }
                    ?.removePrefix("ENC:")
                    ?.let { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
            }

            val vault = EncryptedGuiSecretVault(
                file = AtomicFile(backingFile),
                encrypt = encrypt,
                decrypt = decrypt,
                clock = { 1700000000000L },
            )
            vault.put("work_pwd", "公司邮箱密码", "S3cr3t#2026!")
            vault.put("otp_pin", "二次验证 PIN", "952700")

            assertEquals(listOf("otp_pin", "work_pwd"), vault.availableIds().map { it.id })
            assertEquals("S3cr3t#2026!", vault.resolveSecret("work_pwd"))
            assertEquals("952700", vault.resolveSecret("otp_pin"))
            assertNull(vault.resolveSecret("missing_key"))

            val rawOnDisk = backingFile.readText(Charsets.UTF_8)
            assertTrue(rawOnDisk.startsWith("ENC:"))
            assertFalse(rawOnDisk.contains("S3cr3t#2026!"))
            assertFalse(rawOnDisk.contains("952700"))

            val reloaded = EncryptedGuiSecretVault(
                file = AtomicFile(backingFile),
                encrypt = encrypt,
                decrypt = decrypt,
            )
            assertEquals(2, reloaded.entries.value.size)
            assertEquals("S3cr3t#2026!", reloaded.resolveSecret("work_pwd"))
            assertEquals(
                listOf("otp_pin" to "952700", "work_pwd" to "S3cr3t#2026!"),
                reloaded.listPlaintextEntries(),
            )

            reloaded.remove("otp_pin")
            assertNull(reloaded.resolveSecret("otp_pin"))
            assertEquals(listOf("work_pwd"), reloaded.availableIds().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects invalid secret id characters`() = runBlocking {
        val dir = Files.createTempDirectory("gui-vault-invalid").toFile()
        try {
            val vault = EncryptedGuiSecretVault(
                file = AtomicFile(File(dir, "gui-secrets.enc")),
                encrypt = { it },
                decrypt = { it },
            )
            vault.put("bad id/with/slash", "备注", "secret")
        } finally {
            dir.deleteRecursively()
        }
    }
}
