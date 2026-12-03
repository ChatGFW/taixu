package top.wkbin.taixu.core.model.bot

import kotlinx.serialization.Serializable

/** DS-Bot 能力包三档挂载模式：常驻加载、清单索引按需挂载（use-pack）、禁用。 */
@Serializable
enum class BotCapabilityTier {
    ALWAYS,
    CATALOG,
    OFF,
}

/** 三层记忆作用域：Bot 个人记忆、群聊共享记忆（仅本群成员可见）、团队全局记忆（全员可读）。 */
@Serializable
enum class MemoryScopeKind {
    BOT,
    GROUP,
    TEAM,
}

/** 群聊共享待办项（group-todo，每群上限 100 条）。 */
@Serializable
data class GroupTodoItem(
    val id: String,
    val groupId: String,
    val title: String,
    val done: Boolean = false,
    val assigneeBotId: String? = null,
    val createdByBotId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * Bot 密钥元数据（明文仅存于加密列并在执行/脱敏层读取，永不进入模型上下文或工具返回）。
 *
 * - [scopeBotId] 为 null 表示对所有非隐私 Bot 可用；非空表示仅限指定 Bot 可用。
 * - [hasValue] 为 false 表示由 Bot 通过 `request-secret` 发起请求、等待用户在待处理面板或详情页填写。
 */
@Serializable
data class BotSecretMeta(
    val name: String,
    val purpose: String,
    val scopeBotId: String? = null,
    val requestedByBotId: String? = null,
    val hasValue: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 记忆发生自动提炼或写入后的轻量界面事件，用于聊天顶栏胶囊提示。 */
@Serializable
data class MemoryUpdateEvent(
    val scopeKind: MemoryScopeKind,
    val targetId: String,
    val summary: String,
    val timestamp: Long,
)
