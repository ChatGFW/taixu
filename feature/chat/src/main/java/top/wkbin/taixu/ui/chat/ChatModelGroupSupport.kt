package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds

/**
 * 解析当前会话在聊天界面与上下文预算圆环中的有效模型快照：
 * - 会话绑定 `group:<id>` 时，返回 `id = "group:<id>"`、`name = 组名称`、底层能力与窗口继承首位健康成员的投影实体；
 * - 会话绑定单模型档案时，返回应用了 `modelVariant` 的档案拷贝；
 * - 会话未显式绑定时，优先回落到全局激活的故障转移组，其次回落到全局激活的单模型档案。
 */
internal fun resolveEffectiveSessionModel(
    models: List<AiModelEntity>,
    groups: List<ModelGroup>,
    session: HarnessSessionEntity?,
): AiModelEntity? {
    val modelsById = models.associateBy { it.id }
    val boundId = session?.modelId?.takeIf { it.isNotBlank() }
    if (boundId != null) {
        val groupId = ModelGroupIds.decode(boundId)
        if (groupId != null) {
            val group = groups.firstOrNull { it.id == groupId } ?: return null
            return synthesizeGroupDisplayEntity(group, modelsById)
        }
        val profile = modelsById[boundId] ?: return null
        val variant = session.modelVariant?.takeIf { it.isNotBlank() }
            ?: profile.model.substringBefore(',').trim()
        return profile.copy(model = variant)
    }
    groups.firstOrNull { it.isActive }?.let { activeGroup ->
        synthesizeGroupDisplayEntity(activeGroup, modelsById)?.let { return it }
    }
    return models.firstOrNull { it.isActive }?.let { active ->
        active.copy(model = active.model.substringBefore(',').trim())
    }
}

internal fun resolveUnderlyingProfileForReasoning(
    models: List<AiModelEntity>,
    groups: List<ModelGroup>,
    sessionModelId: String?,
): AiModelEntity? {
    val modelsById = models.associateBy { it.id }
    val boundGroupId = ModelGroupIds.decode(sessionModelId)
    if (boundGroupId != null) {
        val group = groups.firstOrNull { it.id == boundGroupId } ?: return null
        return group.members.firstOrNull { it.enabled && it.modelId in modelsById }?.let { modelsById[it.modelId] }
    }
    if (!sessionModelId.isNullOrBlank()) return modelsById[sessionModelId]
    groups.firstOrNull { it.isActive }?.let { activeGroup ->
        activeGroup.members.firstOrNull { it.enabled && it.modelId in modelsById }?.let { return modelsById[it.modelId] }
    }
    return models.firstOrNull { it.isActive }
}

internal fun formatGroupChainSubtitle(
    group: ModelGroup,
    modelsById: Map<String, AiModelEntity>,
): String {
    val chain = group.members.filter { it.enabled }.mapNotNull { m ->
        val profile = modelsById[m.modelId] ?: return@mapNotNull null
        m.modelVariant?.takeIf { it.isNotBlank() } ?: profile.model.substringBefore(',').trim().ifBlank { profile.name }
    }
    return if (chain.isEmpty()) "" else chain.joinToString(" → ")
}

private fun synthesizeGroupDisplayEntity(
    group: ModelGroup,
    modelsById: Map<String, AiModelEntity>,
): AiModelEntity? {
    val primaryMember = group.members.firstOrNull { it.enabled && it.modelId in modelsById } ?: return null
    val primaryProfile = modelsById[primaryMember.modelId] ?: return null
    val concrete = primaryMember.modelVariant?.takeIf { it.isNotBlank() }
        ?: primaryProfile.model.substringBefore(',').trim()
    return primaryProfile.copy(
        id = ModelGroupIds.encode(group.id),
        name = group.name,
        model = concrete,
    )
}
