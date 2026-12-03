package top.wkbin.taixu.core.database.repository

import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import top.wkbin.taixu.core.database.BotSecretDao
import top.wkbin.taixu.core.database.BotSecretEntity
import top.wkbin.taixu.core.database.GroupTodoDao
import top.wkbin.taixu.core.database.GroupTodoEntity
import top.wkbin.taixu.core.model.bot.BotSecretMeta
import top.wkbin.taixu.core.model.bot.GroupTodoItem
import top.wkbin.taixu.core.security.SecretManager

interface GroupTodoRepository {
    fun observeForGroup(groupId: String): Flow<List<GroupTodoItem>>
    suspend fun listForGroup(groupId: String): List<GroupTodoItem>
    suspend fun addTodo(
        groupId: String,
        title: String,
        assigneeBotId: String? = null,
        createdByBotId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): GroupTodoItem
    suspend fun setDone(groupId: String, todoId: String, done: Boolean, now: Long = System.currentTimeMillis()): GroupTodoItem?
    suspend fun removeTodo(groupId: String, todoId: String): Boolean
    suspend fun clearCompleted(groupId: String): Int

    companion object {
        const val MAX_TODOS_PER_GROUP = 100
    }
}

interface BotSecretRepository {
    fun observeAll(): Flow<List<BotSecretMeta>>
    fun observePendingRequests(): Flow<List<BotSecretMeta>>
    suspend fun listForBot(botId: String, isPrivate: Boolean): List<BotSecretMeta>
    suspend fun requestSecret(
        name: String,
        purpose: String,
        requestedByBotId: String,
        privateOnly: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): BotSecretMeta
    suspend fun saveSecretValue(
        name: String,
        rawValue: String,
        purpose: String? = null,
        scopeBotId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): BotSecretMeta
    suspend fun deleteSecret(name: String): Boolean
    suspend fun deleteForBot(botId: String)
    /** 返回允许注入到指定 Bot 执行环境的变量表（`TAIXU_SECRET_<NAME>` -> 明文）。 */
    suspend fun resolveEnvForBot(botId: String, isPrivate: Boolean): Map<String, String>
    /** 返回所有已保存的密钥明文（仅用于出站脱敏，严禁暴露给模型）。 */
    suspend fun listAllPlaintextValues(): List<Pair<String, String>>

    companion object {
        val SECRET_NAME_REGEX = Regex("^[A-Z][A-Z0-9_]{1,47}$")
        const val ENV_PREFIX = "TAIXU_SECRET_"

        fun normalizeSecretName(raw: String): String {
            val cleaned = raw.trim().uppercase().replace('-', '_')
                .removePrefix(ENV_PREFIX)
                .removePrefix("DSH_SECRET_")
            require(SECRET_NAME_REGEX.matches(cleaned)) {
                "密钥名称须以大写字母开头，仅含大写字母、数字或下划线（2–48 位），如 GITHUB_TOKEN"
            }
            return cleaned
        }
    }
}

class RoomGroupTodoRepository(private val dao: GroupTodoDao) : GroupTodoRepository {
    override fun observeForGroup(groupId: String): Flow<List<GroupTodoItem>> =
        dao.observeForGroup(groupId).map { rows -> rows.map { it.toModel() } }

    override suspend fun listForGroup(groupId: String): List<GroupTodoItem> =
        dao.listForGroup(groupId).map { it.toModel() }

    override suspend fun addTodo(
        groupId: String,
        title: String,
        assigneeBotId: String?,
        createdByBotId: String?,
        now: Long,
    ): GroupTodoItem {
        val cleanTitle = title.trim().take(240)
        require(cleanTitle.isNotEmpty()) { "待办标题不能为空" }
        require(dao.countForGroup(groupId) < GroupTodoRepository.MAX_TODOS_PER_GROUP) {
            "本群待办已达上限（${GroupTodoRepository.MAX_TODOS_PER_GROUP} 条），请先清理已完成项"
        }
        val item = GroupTodoItem(
            id = UUID.randomUUID().toString().take(8),
            groupId = groupId,
            title = cleanTitle,
            done = false,
            assigneeBotId = assigneeBotId,
            createdByBotId = createdByBotId,
            createdAt = now,
            updatedAt = now,
        )
        dao.upsert(item.toEntity())
        return item
    }

    override suspend fun setDone(groupId: String, todoId: String, done: Boolean, now: Long): GroupTodoItem? {
        val existing = dao.findById(todoId)?.takeIf { it.groupId == groupId } ?: return null
        val updated = existing.copy(done = done, updatedAt = now)
        dao.upsert(updated)
        return updated.toModel()
    }

    override suspend fun removeTodo(groupId: String, todoId: String): Boolean =
        dao.deleteById(groupId, todoId) > 0

    override suspend fun clearCompleted(groupId: String): Int = dao.clearCompleted(groupId)
}

class RoomBotSecretRepository(
    private val dao: BotSecretDao,
    private val secretManager: SecretManager,
) : BotSecretRepository {
    override fun observeAll(): Flow<List<BotSecretMeta>> =
        dao.observeAll().map { rows -> rows.map { it.toMeta() } }

    override fun observePendingRequests(): Flow<List<BotSecretMeta>> =
        dao.observePendingRequests().map { rows -> rows.map { it.toMeta() } }

    override suspend fun listForBot(botId: String, isPrivate: Boolean): List<BotSecretMeta> =
        dao.listAll()
            .filter { it.isAuthorizedFor(botId, isPrivate) || it.requestedByBotId == botId }
            .map { it.toMeta() }

    override suspend fun requestSecret(
        name: String,
        purpose: String,
        requestedByBotId: String,
        privateOnly: Boolean,
        now: Long,
    ): BotSecretMeta {
        val normalized = BotSecretRepository.normalizeSecretName(name)
        val cleanPurpose = purpose.trim().take(200).ifEmpty { "调用外部服务所需凭据" }
        val existing = dao.findByName(normalized)
        if (existing != null && existing.ciphertext.isNotEmpty()) {
            return existing.toMeta()
        }
        val entity = BotSecretEntity(
            name = normalized,
            purpose = cleanPurpose,
            scopeBotId = if (privateOnly) requestedByBotId else existing?.scopeBotId,
            requestedByBotId = requestedByBotId,
            ciphertext = "",
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        dao.upsert(entity)
        return entity.toMeta()
    }

    override suspend fun saveSecretValue(
        name: String,
        rawValue: String,
        purpose: String?,
        scopeBotId: String?,
        now: Long,
    ): BotSecretMeta {
        val normalized = BotSecretRepository.normalizeSecretName(name)
        val trimmed = rawValue.trim()
        require(trimmed.length >= 4) { "密钥长度至少 4 个字符" }
        val existing = dao.findByName(normalized)
        val encrypted = secretManager.encrypt(trimmed)
        val entity = BotSecretEntity(
            name = normalized,
            purpose = purpose?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
                ?: existing?.purpose ?: "用户手动配置的凭据",
            scopeBotId = scopeBotId,
            requestedByBotId = existing?.requestedByBotId,
            ciphertext = encrypted,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        dao.upsert(entity)
        return entity.toMeta()
    }

    override suspend fun deleteSecret(name: String): Boolean =
        dao.deleteByName(BotSecretRepository.normalizeSecretName(name)) > 0

    override suspend fun deleteForBot(botId: String) = dao.deleteForBot(botId)

    override suspend fun resolveEnvForBot(botId: String, isPrivate: Boolean): Map<String, String> =
        dao.listAll()
            .filter { it.ciphertext.isNotEmpty() && it.isAuthorizedFor(botId, isPrivate) }
            .mapNotNull { row ->
                val plain = secretManager.decrypt(row.ciphertext)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                "${BotSecretRepository.ENV_PREFIX}${row.name}" to plain
            }
            .toMap()

    override suspend fun listAllPlaintextValues(): List<Pair<String, String>> =
        dao.listAll()
            .filter { it.ciphertext.isNotEmpty() }
            .mapNotNull { row ->
                val plain = secretManager.decrypt(row.ciphertext)?.takeIf { it.length >= 4 } ?: return@mapNotNull null
                row.name to plain
            }
}

private fun BotSecretEntity.isAuthorizedFor(botId: String, isPrivate: Boolean): Boolean =
    if (scopeBotId != null) scopeBotId == botId else !isPrivate

private fun BotSecretEntity.toMeta() = BotSecretMeta(
    name = name,
    purpose = purpose,
    scopeBotId = scopeBotId,
    requestedByBotId = requestedByBotId,
    hasValue = ciphertext.isNotEmpty(),
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun GroupTodoEntity.toModel() = GroupTodoItem(
    id = id,
    groupId = groupId,
    title = title,
    done = done,
    assigneeBotId = assigneeBotId,
    createdByBotId = createdByBotId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun GroupTodoItem.toEntity() = GroupTodoEntity(
    id = id,
    groupId = groupId,
    title = title,
    done = done,
    assigneeBotId = assigneeBotId,
    createdByBotId = createdByBotId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
