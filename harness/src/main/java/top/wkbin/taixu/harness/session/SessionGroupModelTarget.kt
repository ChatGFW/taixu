package top.wkbin.taixu.harness.session

import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.AiModelRepository
import top.wkbin.taixu.core.database.repository.ModelGroupRepository
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds

/**
 * 会话模型切换的目标快照：统一承载单模型档案与故障转移组（按组内首位可用成员估算上下文窗口预算）。
 */
internal data class ResolvedSwitchTarget(
    val persistedModelId: String,
    val persistedVariant: String?,
    val budgetProfile: AiModelEntity,
    val budgetVariant: String?,
    val displayLabel: String,
)

internal suspend fun resolveSwitchTarget(
    selectionId: String?,
    variant: String?,
    modelDao: AiModelRepository,
    groupRepository: ModelGroupRepository?,
): ResolvedSwitchTarget? {
    val trimmedId = selectionId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val groupId = ModelGroupIds.decode(trimmedId)
    if (groupId != null) {
        val group = groupRepository?.findGroup(groupId) ?: return null
        val (primaryProfile, primaryVariant, validCount) = resolvePrimaryGroupMember(group, modelDao) ?: return null
        val canonicalId = ModelGroupIds.encode(group.id)
        val primaryName = SessionModelSwitcher.modelLabel(primaryProfile, primaryVariant)
        val suffix = if (validCount > 1) "（主用 $primaryName 等 $validCount 项）" else "（$primaryName）"
        return ResolvedSwitchTarget(
            persistedModelId = canonicalId,
            persistedVariant = null,
            budgetProfile = primaryProfile,
            budgetVariant = primaryVariant,
            displayLabel = "${group.name}$suffix",
        )
    }
    val profile = modelDao.findById(trimmedId) ?: return null
    val resolvedVariant = SessionModelSwitcher.canonicalVariant(profile, variant)
    return ResolvedSwitchTarget(
        persistedModelId = profile.id,
        persistedVariant = resolvedVariant,
        budgetProfile = profile,
        budgetVariant = resolvedVariant,
        displayLabel = SessionModelSwitcher.modelLabel(profile, resolvedVariant),
    )
}

private suspend fun resolvePrimaryGroupMember(
    group: ModelGroup,
    modelDao: AiModelRepository,
): Triple<AiModelEntity, String?, Int>? {
    var firstMatch: Pair<AiModelEntity, String?>? = null
    var validCount = 0
    for (member in group.members) {
        if (!member.enabled) continue
        val profile = modelDao.findById(member.modelId) ?: continue
        validCount++
        if (firstMatch == null) {
            firstMatch = profile to SessionModelSwitcher.canonicalVariant(profile, member.modelVariant)
        }
    }
    val (profile, variant) = firstMatch ?: return null
    return Triple(profile, variant, validCount)
}
