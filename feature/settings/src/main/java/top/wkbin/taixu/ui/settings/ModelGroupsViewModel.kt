package top.wkbin.taixu.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.database.AiModelRepository
import top.wkbin.taixu.core.database.repository.ModelGroupRepository
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupMember

/**
 * 故障转移模型组设置页独立 ViewModel：避免继续膨胀 SettingsViewModel。
 */
class ModelGroupsViewModel(
    private val groupRepository: ModelGroupRepository,
    private val modelRepository: AiModelRepository,
) : ViewModel() {

    val groups: StateFlow<List<ModelGroup>> = groupRepository.observeGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val models: StateFlow<List<AiModelEntity>> = modelRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    suspend fun loadGroup(groupId: String): ModelGroup? = groupRepository.findGroup(groupId)

    suspend fun saveGroup(
        id: String?,
        name: String,
        description: String,
        fallbackPolicy: ModelFallbackPolicy,
        members: List<ModelGroupMember>,
    ) {
        val now = System.currentTimeMillis()
        val existing = id?.let { groupRepository.findGroup(it) }
        val normalizedMembers = members.mapIndexed { index, item ->
            item.copy(
                modelId = item.modelId.trim(),
                modelVariant = item.modelVariant?.trim()?.takeIf { it.isNotEmpty() },
                sortOrder = index,
            )
        }
        groupRepository.saveGroup(
            ModelGroup(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.trim(),
                description = description.trim(),
                fallbackPolicy = fallbackPolicy,
                isActive = existing?.isActive ?: false,
                members = normalizedMembers,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
            ),
        )
    }

    fun activateGroup(groupId: String) {
        viewModelScope.launch {
            groupRepository.activateGroup(groupId)
        }
    }

    fun deleteGroup(groupId: String) {
        viewModelScope.launch {
            groupRepository.deleteGroup(groupId)
        }
    }
}
