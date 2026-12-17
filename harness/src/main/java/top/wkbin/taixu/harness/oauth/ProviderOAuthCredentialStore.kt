package top.wkbin.taixu.harness.oauth

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.security.SecretManager

/** Provider OAuth 凭据持久化契约；明文令牌严禁进 Room/DataStore/系统备份。 */
interface ProviderOAuthStorage {
    fun loadAll(): Map<String, ProviderOAuthCredential>
    fun save(credential: ProviderOAuthCredential)
    fun delete(providerId: String)
}

/**
 * 生产加密存储：使用 [SecretManager]（AndroidKeyStore AES-GCM）加密序列化后原子写入
 * `noBackupFilesDir/provider-oauth/credentials.enc`（排除在 Android 自动备份之外）。
 */
class EncryptedProviderOAuthStore(
    private val context: Context,
    private val secretManager: SecretManager,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ProviderOAuthStorage {
    private val lock = Any()
    private val file: File
        get() = File(context.noBackupFilesDir, "provider-oauth/credentials.enc")

    override fun loadAll(): Map<String, ProviderOAuthCredential> = synchronized(lock) {
        loadAllInternal(strict = false)
    }

    override fun save(credential: ProviderOAuthCredential): Unit = synchronized(lock) {
        val current = loadAllInternal(strict = true).toMutableMap()
        current[credential.providerId] = credential
        writeAtomic(current)
    }

    override fun delete(providerId: String): Unit = synchronized(lock) {
        val current = loadAllInternal(strict = false).toMutableMap()
        if (current.remove(providerId) != null) {
            writeAtomic(current)
        }
    }

    private fun loadAllInternal(strict: Boolean): Map<String, ProviderOAuthCredential> {
        val target = file
        if (!target.isFile) return emptyMap()
        val ciphertext = runCatching { target.readText() }.getOrElse { err ->
            if (strict) throw IllegalStateException("无法读取已有 OAuth 凭据存储，已中止写入以防覆盖", err)
            return emptyMap()
        }
        if (ciphertext.isBlank()) return emptyMap()
        val plain = secretManager.decrypt(ciphertext)
        if (plain == null) {
            if (strict) throw IllegalStateException("无法解密已有 OAuth 凭据存储，已中止写入以防覆盖其他账号")
            return emptyMap()
        }
        return runCatching { json.decodeFromString<Map<String, ProviderOAuthCredential>>(plain) }
            .getOrElse { err ->
                if (strict) throw IllegalStateException("OAuth 凭据存储解析失败，已中止写入以防覆盖其他账号", err)
                emptyMap()
            }
    }

    private fun writeAtomic(entries: Map<String, ProviderOAuthCredential>) {
        val target = file
        target.parentFile?.mkdirs()
        val encoded = json.encodeToString(entries)
        val encrypted = secretManager.encrypt(encoded)
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(encrypted)
        if (!temp.renameTo(target)) {
            target.writeText(encrypted)
            temp.delete()
        }
    }
}

/** 纯 JVM 单元测试用内存凭据仓储。 */
class InMemoryProviderOAuthStore : ProviderOAuthStorage {
    private val map = ConcurrentHashMap<String, ProviderOAuthCredential>()

    override fun loadAll(): Map<String, ProviderOAuthCredential> = map.toMap()

    override fun save(credential: ProviderOAuthCredential) {
        map[credential.providerId] = credential
    }

    override fun delete(providerId: String) {
        map.remove(providerId)
    }
}
