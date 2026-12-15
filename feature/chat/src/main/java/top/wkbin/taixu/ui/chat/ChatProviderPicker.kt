package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import top.wkbin.taixu.ui.miuix.ButtonDefaults
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.core.model.ModelGroupIds
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.*

@Composable
internal fun ModelDialog(
    models: List<AiModelEntity>,
    selectedProfileId: String?,
    selectedModelVariant: String?,
    providerModelIds: List<String>,
    discoveringProviderModels: Boolean,
    providerModelDiscoveryError: String?,
    modelPickerProfileId: String?,
    onDismiss: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onSelectSubModel: (profileId: String, subModel: String) -> Unit,
    onOpenModelPicker: (String) -> Unit,
    onCloseModelPicker: () -> Unit,
    onRefreshModels: (String) -> Unit,
    onSwitchModel: (profileId: String, modelId: String) -> Unit,
    onCreate: () -> Unit,
    onDelete: (String) -> Unit,
    groups: List<ModelGroup> = emptyList(),
) {
    val searchState = rememberTextFieldState()
    val query = searchState.text.toString()
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    val pickingProfile = models.firstOrNull { it.id == modelPickerProfileId }
    if (pickingProfile != null) {
        ProviderModelPickerDialog(
            profile = pickingProfile,
            selectedModelVariant = selectedModelVariant.takeIf { pickingProfile.id == selectedProfileId },
            modelIds = providerModelIds, discovering = discoveringProviderModels, error = providerModelDiscoveryError,
            onDismiss = onCloseModelPicker, onRefresh = { onRefreshModels(pickingProfile.id) },
            onSelect = { onSwitchModel(pickingProfile.id, it) },
        )
        return
    }
    val modelsById = remember(models) { models.associateBy { it.id } }
    val filteredGroups = remember(groups, query, modelsById) {
        groups.filter { group ->
            val chain = formatGroupChainSubtitle(group, modelsById)
            chain.isNotBlank() && (query.isBlank() ||
                group.name.contains(query.trim(), ignoreCase = true) ||
                chain.contains(query.trim(), ignoreCase = true))
        }
    }
    val filtered = remember(models, query, selectedProfileId, selectedModelVariant) {
        models.filter { query.isBlank() || listOfNotNull(it.name, it.provider, it.model, selectedModelVariant.takeIf { _ -> it.id == selectedProfileId }).any { value -> value.contains(query.trim(), true) } }
    }
    RuntimeSelectionSheet(
        title = stringResource(R.string.chat_select_model),
        subtitle = stringResource(R.string.chat_select_provider_hint),
        onDismissRequest = onDismiss,
        actions = {
            RuntimeFilledTonalButton(onClick = { onDismiss(); onCreate() }, modifier = Modifier.fillMaxWidth()) {
                RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_add_model))
            }
        },
    ) {
        RuntimeSheetSearchBar(
            state = searchState,
            modifier = Modifier.fillMaxWidth(),
            placeholder = stringResource(R.string.chat_search_provider),
        )
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).runtimeListScrollEffects(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (filteredGroups.isEmpty() && filtered.isEmpty()) item {
                Text(stringResource(if (models.isEmpty() && groups.isEmpty()) R.string.chat_no_models else R.string.chat_no_matching_models),
                    Modifier.padding(vertical = 24.dp), style = RuntimeTheme.typography.bodyMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant)
            }
            if (filteredGroups.isNotEmpty()) {
                item(key = "groups-header") {
                    Text(
                        "故障转移组",
                        style = RuntimeTheme.typography.labelMedium,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }
                items(filteredGroups, key = { "group-${it.id}" }) { group ->
                    val encodedId = ModelGroupIds.encode(group.id)
                    val isSelected = selectedProfileId == encodedId
                    val chain = formatGroupChainSubtitle(group, modelsById)
                    RuntimeSelectionRow(
                        headline = group.name,
                        selected = isSelected,
                        supportingText = chain,
                        onClick = { onSelectProfile(encodedId); onDismiss() },
                        leadingContent = {
                            RuntimeIcon(
                                RuntimeIconName.Hub,
                                Modifier.size(26.dp),
                                tint = if (isSelected) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                if (filtered.isNotEmpty()) {
                    item(key = "profiles-header") {
                        Text(
                            "单模型档案",
                            style = RuntimeTheme.typography.labelMedium,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                }
            }
            items(filtered, key = { it.id }) { profile ->
                val current = profile.id == selectedProfileId
                val options = providerModelOptions(profile.model, selectedModelVariant.takeIf { current })
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuntimeSelectionRow(
                        headline = profile.name.ifBlank { profile.provider }, selected = current,
                        supportingText = profile.provider.takeUnless { it.equals(profile.name, ignoreCase = true) },
                        onClick = { onSelectProfile(profile.id) },
                        leadingContent = {
                            ModelBadge(modelId = selectedModelVariant.takeIf { current } ?: profile.model,
                                providerIdOrName = profile.provider, size = 32.dp)
                        },
                        trailingContent = {
                            RuntimeIconButton({ deleteTargetId = profile.id },
                                contentDescription = stringResource(R.string.chat_delete_model_profile)) {
                                RuntimeIcon(RuntimeIconName.Trash, Modifier.size(20.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (options.size > 1) {
                            val optionListState = rememberLazyListState()
                            LazyRow(Modifier.weight(1f).horizontalEdgeFade(optionListState), state = optionListState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(options) { modelId ->
                                    RuntimeFilterChip(selected = current && modelId == selectedModelVariant,
                                        onClick = { onSelectSubModel(profile.id, modelId); onDismiss() },
                                        shape = RuntimeTheme.shapes.small,
                                        label = { Text(modelId, Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                                }
                            }
                        } else Text(options.firstOrNull().orEmpty().ifBlank { stringResource(R.string.chat_model_not_set) },
                            Modifier.weight(1f), style = RuntimeTheme.typography.bodyMedium,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        RuntimeTextButton({ onOpenModelPicker(profile.id) }) { Text(stringResource(R.string.chat_switch_model)) }
                    }
                }
            }
        }
    }
    deleteTargetId?.let { targetId ->
        RuntimeAlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = { Text(stringResource(R.string.chat_delete_model_title)) },
            text = { Text(stringResource(R.string.chat_delete_model_message)) },
            confirmButton = {
                RuntimeTextButton(
                    onClick = { deleteTargetId = null; onDelete(targetId) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RuntimeTheme.colorScheme.error,
                        contentColor = RuntimeTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.chat_confirm_delete), color = RuntimeTheme.colorScheme.onError)
                }
            },
            dismissButton = { RuntimeTextButton({ deleteTargetId = null }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}
