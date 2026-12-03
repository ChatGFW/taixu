package top.wkbin.taixu.harness.bot

import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository

/**
 * 为已授权的 Bot 会话注入 `TAIXU_SECRET_<NAME>` 环境变量，并在工具输出及上下文预览中将已知密钥值掩码为 `[secret:<NAME>]`。
 *
 * 掩码规则对齐 DS-Bot：
 * - 长度 ≥ 8 的凭据值在任意位置替换；
 * - 长度 4..7 的短凭据（如 4 位 PIN）仅在两侧均非字母数字时替换，避免破坏正常英文单词或路径。
 */
class BotSecretEnvironmentResolver(
    private val botRepository: PersonaBotRepository,
    private val secretRepository: BotSecretRepository,
) {
    suspend fun environmentForSession(sessionId: String): Map<String, String> {
        if (sessionId.isBlank()) return emptyMap()
        val bot = botRepository.getBotBySessionId(sessionId) ?: return emptyMap()
        return secretRepository.resolveEnvForBot(bot.id, bot.isPrivate)
    }

    suspend fun createMasker(): (String) -> String {
        val entries = runCatching { secretRepository.listAllPlaintextValues() }
            .getOrDefault(emptyList())
            .sortedByDescending { it.second.length }
        if (entries.isEmpty()) return { it }
        return { raw -> maskWithEntries(raw, entries) }
    }

    companion object {
        fun maskWithEntries(raw: String, entries: List<Pair<String, String>>): String {
            if (raw.isEmpty() || entries.isEmpty()) return raw
            var current = raw
            for ((name, secret) in entries) {
                if (secret.length < 4) continue
                val placeholder = "[secret:$name]"
                current = if (secret.length >= 8) {
                    current.replace(secret, placeholder)
                } else {
                    val escaped = Regex.escape(secret)
                    Regex("(?<![A-Za-z0-9])$escaped(?![A-Za-z0-9])").replace(current, placeholder)
                }
            }
            return current
        }
    }
}
