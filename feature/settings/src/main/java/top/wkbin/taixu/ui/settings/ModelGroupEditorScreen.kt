package top.wkbin.taixu.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroupMember
import top.wkbin.taixu.ui.components.EmptyPanel
import top.wkbin.taixu.ui.components.ModelBadge
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeTopBar
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
import top.wkbin.taixu.ui.components.runtimeScrollContentPadding
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.yukonga.miuix.kmp.basic.Text

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelGroupEditorScreen(
    groupId: String? = null,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    viewModel: ModelGroupsViewModel? = previewOrNull { koinViewModel() },
) {
    val models by viewModel?.models?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val modelsById = remember(models) { models.associateBy { it.id } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loaded by rememberSaveable(groupId) { mutableStateOf(groupId == null) }
    var name by rememberSaveable(groupId) { mutableStateOf("") }
    var description by rememberSaveable(groupId) { mutableStateOf("") }
    var policyId by rememberSaveable(groupId) { mutableStateOf(ModelFallbackPolicy.RETRYABLE_FAILURES.id) }
    var members by remember(groupId) { mutableStateOf<List<ModelGroupMember>>(emptyList()) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(groupId, viewModel) {
        if (groupId != null && viewModel != null && !loaded) {
            viewModel.loadGroup(groupId)?.let { existing ->
                name = existing.name
                description = existing.description
                policyId = existing.fallbackPolicy.id
                members = existing.members
            }
            loaded = true
        }
    }

    val selectedPolicy = ModelFallbackPolicy.fromId(policyId)

    Scaffold(
        containerColor = RuntimeTheme.colorScheme.surface,
        topBar = {
            RuntimeTopBar(
                title = if (groupId == null) "新建故障转移组" else "编辑故障转移组",
                onBack = onBack,
                actions = {
                    RuntimeIconButton(
                        onClick = { showAddDialog = true },
                        contentDescription = "添加候选模型",
                    ) {
                        RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = runtimeScrollViewport(padding)
                .fillMaxSize()
                .imePadding()
                .runtimeListScrollEffects(),
            contentPadding = runtimeScrollContentPadding(
                padding,
                runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
            ),
            verticalArrangement = Arrangement.spacedBy(RuntimeSpacing.cardGap),
        ) {
            item(key = "group-basic") {
                Column(verticalArrangement = Arrangement.spacedBy(RuntimeSpacing.cardGap)) {
                    RuntimeFilledTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("模型组名称（如：编程主力 / 无人值守容灾）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    RuntimeFilledTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("用途说明（可选）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }

            item(key = "group-policy") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeSectionTitle("自动降级策略")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RuntimeFilterChip(
                            selected = selectedPolicy == ModelFallbackPolicy.RETRYABLE_FAILURES,
                            onClick = { policyId = ModelFallbackPolicy.RETRYABLE_FAILURES.id },
                            shape = RuntimeTheme.shapes.small,
                            label = { Text("常规容灾（429/欠费/5xx/超时）") },
                        )
                        RuntimeFilterChip(
                            selected = selectedPolicy == ModelFallbackPolicy.ANY_ERROR,
                            onClick = { policyId = ModelFallbackPolicy.ANY_ERROR.id },
                            shape = RuntimeTheme.shapes.small,
                            label = { Text("激进容灾（任意远端报错均降级）") },
                        )
                    }
                    Text(
                        "请求始终优先命中首位健康模型以保持前缀缓存与原生推理链；触发故障后自动冷却并切换至下一顺位并重新计算上下文窗口。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "group-members-header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    RuntimeSectionTitle("主备顺位链（${members.size}）")
                    RuntimeFilledTonalButton(onClick = { showAddDialog = true }) {
                        RuntimeIcon(RuntimeIconName.Plus, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("添加模型")
                    }
                }
            }

            if (members.isEmpty()) {
                item(key = "group-members-empty") {
                    EmptyPanel(
                        RuntimeIconName.Hub,
                        "尚未添加候选模型",
                        "建议按「主力模型 → 同级备选 → 高性价比兜底」顺序排列",
                    )
                }
            }

            itemsIndexed(
                items = members,
                key = { index, m -> "${m.modelId}::${m.modelVariant.orEmpty()}::$index" },
            ) { index, member ->
                GroupMemberOrderRow(
                    index = index,
                    total = members.size,
                    member = member,
                    entity = modelsById[member.modelId],
                    onMoveUp = {
                        if (index > 0) {
                            members = members.toMutableList().apply {
                                val item = removeAt(index)
                                add(index - 1, item)
                            }
                        }
                    },
                    onMoveDown = {
                        if (index < members.lastIndex) {
                            members = members.toMutableList().apply {
                                val item = removeAt(index)
                                add(index + 1, item)
                            }
                        }
                    },
                    onToggleEnabled = { enabled ->
                        members = members.mapIndexed { i, m -> if (i == index) m.copy(enabled = enabled) else m }
                    },
                    onRemove = {
                        members = members.filterIndexed { i, _ -> i != index }
                    },
                )
            }

            item(key = "group-actions") {
                Spacer(Modifier.height(4.dp))
                RuntimeActionRow(spacing = 20.dp) {
                    RuntimeTextButton(onClick = onBack, enabled = !saving) { Text("取消") }
                    RuntimeButton(
                        enabled = !saving,
                        onClick = {
                            val trimmedName = name.trim()
                            if (trimmedName.isBlank()) {
                                Toast.makeText(context, "请输入模型组名称", Toast.LENGTH_SHORT).show()
                                return@RuntimeButton
                            }
                            if (members.none { it.enabled && it.modelId in modelsById }) {
                                Toast.makeText(context, "请至少保留一个已启用的有效模型成员", Toast.LENGTH_SHORT).show()
                                return@RuntimeButton
                            }
                            saving = true
                            scope.launch {
                                runCatching {
                                    viewModel?.saveGroup(
                                        id = groupId,
                                        name = trimmedName,
                                        description = description,
                                        fallbackPolicy = selectedPolicy,
                                        members = members,
                                    )
                                }.onSuccess {
                                    saving = false
                                    onSaved()
                                }.onFailure { err ->
                                    saving = false
                                    Toast.makeText(context, err.message ?: "保存失败", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    ) {
                        Text("保存模型组")
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddModelGroupMemberDialog(
            models = models,
            existingMembers = members,
            onAdd = { modelId, variant ->
                members = members + ModelGroupMember(
                    modelId = modelId,
                    modelVariant = variant,
                    sortOrder = members.size,
                    enabled = true,
                )
            },
            onDismiss = { showAddDialog = false },
        )
    }
}

@Composable
private fun GroupMemberOrderRow(
    index: Int,
    total: Int,
    member: ModelGroupMember,
    entity: AiModelEntity?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val roleTag = if (index == 0) "#1 主力" else "#${index + 1} 备选"
    val concreteModel = member.modelVariant?.takeIf { it.isNotBlank() }
        ?: entity?.model?.substringBefore(',')?.trim().orEmpty()
    val title = entity?.name?.ifBlank { entity.provider } ?: "已删除档案（${member.modelId.take(8)}）"
    val subtitle = if (entity != null) {
        "$roleTag · ${entity.provider} · $concreteModel"
    } else {
        "$roleTag · 原模型档案已不存在，建议移除"
    }

    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        contentPadding = PaddingValues(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ModelBadge(
                modelId = concreteModel,
                providerIdOrName = entity?.provider ?: "Custom",
                size = 32.dp,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = RuntimeTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = RuntimeTheme.typography.bodySmall,
                    color = if (entity == null) RuntimeTheme.colorScheme.error else RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RuntimeSwitch(checked = member.enabled, onCheckedChange = onToggleEnabled)
            RuntimeIconButton(onClick = onMoveUp, enabled = index > 0, contentDescription = "上移顺位") {
                RuntimeIcon(RuntimeIconName.ChevronUp, Modifier.size(18.dp))
            }
            RuntimeIconButton(onClick = onMoveDown, enabled = index < total - 1, contentDescription = "下移顺位") {
                RuntimeIcon(RuntimeIconName.ChevronDown, Modifier.size(18.dp))
            }
            RuntimeIconButton(onClick = onRemove, contentDescription = "移除成员") {
                RuntimeIcon(RuntimeIconName.Trash, Modifier.size(18.dp), RuntimeTheme.colorScheme.error)
            }
        }
    }
}
