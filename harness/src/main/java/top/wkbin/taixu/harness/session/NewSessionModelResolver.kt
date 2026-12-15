package top.wkbin.taixu.harness.session

import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds

internal data class NewSessionModelBinding(
    val modelId: String?,
    val modelVariant: String?,
)

/**
 * 为新建会话解析默认模型绑定（借鉴 dsh-Go `#3687` 失效默认预设回退策略）：
 * 1. 全局激活了包含至少一个健康成员的故障转移组 -> 绑定 `group:<id>`；
 * 2. 否则使用当前激活的单模型档案及其首选具体模型；
 * 3. 若激活模型已删除但仓库仍存在可用档案 -> 自动回落到首个可用档案，避免新会话陷入无模型可用。
 */
internal fun resolveNewSessionDefaultBinding(
    activeGroup: ModelGroup?,
    activeModel: AiModelEntity?,
    allModels: List<AiModelEntity>,
): NewSessionModelBinding {
    val availableIds = allModels.asSequence().map { it.id }.toHashSet()
    if (activeGroup != null && activeGroup.members.any { it.enabled && it.modelId in availableIds }) {
        return NewSessionModelBinding(
            modelId = ModelGroupIds.encode(activeGroup.id),
            modelVariant = null,
        )
    }
    if (activeModel != null) {
        return NewSessionModelBinding(
            modelId = activeModel.id,
            modelVariant = firstVariantOf(activeModel.model),
        )
    }
    val fallback = allModels.firstOrNull() ?: return NewSessionModelBinding(null, null)
    return NewSessionModelBinding(
        modelId = fallback.id,
        modelVariant = firstVariantOf(fallback.model),
    )
}

private fun firstVariantOf(raw: String): String? =
    raw.substringBefore(',').trim().takeIf { it.isNotBlank() }
