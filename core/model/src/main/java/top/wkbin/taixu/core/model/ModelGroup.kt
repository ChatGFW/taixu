package top.wkbin.taixu.core.model

import kotlinx.serialization.Serializable

/**
 * 统一模型组绑定标识编码：在复用既有 `modelId` 持久化槽位（会话 / 子智能体 / Bot）时，
 * 通过固定前缀 `group:` 与普通模型档案 UUID 严格区分，零表字段侵入且向后兼容。
 */
object ModelGroupIds {
    const val PREFIX = "group:"

    fun encode(groupId: String): String = "$PREFIX${groupId.trim()}"

    fun decode(selection: String?): String? {
        val trimmed = selection?.trim() ?: return null
        if (!trimmed.startsWith(PREFIX, ignoreCase = true)) return null
        return trimmed.substring(PREFIX.length).trim().takeIf { it.isNotEmpty() }
    }

    fun isGroupSelection(selection: String?): Boolean = decode(selection) != null
}

/**
 * 故障转移触发策略：仅允许有序粘性降级，不做会击穿前缀缓存与原生推理链的轮询负载均衡。
 */
@Serializable
enum class ModelFallbackPolicy(val id: String) {
    /** 默认：仅在 429 限流、额度耗尽、5xx、网络连接失败、首包超时或连续空响应时切换到下一顺位模型。 */
    RETRYABLE_FAILURES("retryable"),

    /** 激进容灾：除用户主动取消与本地流解析异常外，任何远端错误（含 4xx 参数/权限异常）均尝试降级。 */
    ANY_ERROR("always");

    companion object {
        fun fromId(id: String?): ModelFallbackPolicy =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: RETRYABLE_FAILURES
    }
}

/**
 * 模型组内的单个有序候选成员。
 * [modelVariant] 非空时指向多模型档案（如 OpenRouter / 聚合网关）中的具体子模型名。
 */
@Serializable
data class ModelGroupMember(
    val modelId: String,
    val modelVariant: String? = null,
    val sortOrder: Int = 0,
    val enabled: Boolean = true,
)

/**
 * 故障转移模型组领域对象（Pure Kotlin）。
 */
@Serializable
data class ModelGroup(
    val id: String,
    val name: String,
    val description: String = "",
    val fallbackPolicy: ModelFallbackPolicy = ModelFallbackPolicy.RETRYABLE_FAILURES,
    val isActive: Boolean = false,
    val members: List<ModelGroupMember> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)
