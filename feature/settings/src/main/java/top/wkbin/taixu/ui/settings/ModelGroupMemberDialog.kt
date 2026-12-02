package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelGroupMember
import top.wkbin.taixu.ui.components.ModelBadge
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * 从已保存的模型档案中向故障转移组追加候选节点（支持多模型档案按具体子模型分别加入）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddModelGroupMemberDialog(
    models: List<AiModelEntity>,
    existingMembers: List<ModelGroupMember>,
    onAdd: (modelId: String, variant: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val existingKeys = remember(existingMembers) {
        existingMembers.mapTo(mutableSetOf()) { m ->
            "${m.modelId}::${m.modelVariant?.lowercase().orEmpty()}"
        }
    }
    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加候选模型") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (models.isEmpty()) {
                    Text(
                        "当前还没有任何模型档案，请先在「模型档案」中添加至少一个供应商档案。",
                        style = RuntimeTheme.typography.bodyMedium,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "点击具体模型即可加入降级顺位末尾；同一供应商档案下的不同子模型可分别加入。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    models.forEach { profile ->
                        val variants = remember(profile.model) {
                            profile.model.split(',').map(String::trim).filter(String::isNotEmpty)
                        }
                        RuntimeCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = RuntimeTheme.colorScheme.surfaceContainerLowest,
                            contentPadding = PaddingValues(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ModelBadge(
                                        modelId = variants.firstOrNull().orEmpty(),
                                        providerIdOrName = profile.provider,
                                        size = 28.dp,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            profile.name.ifBlank { profile.provider },
                                            style = RuntimeTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            profile.provider,
                                            style = RuntimeTheme.typography.labelSmall,
                                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val options = if (variants.isEmpty()) listOf<String?>(null) else variants
                                    options.forEach { variant ->
                                        val normalizedVariant = if (variants.size <= 1) null else variant
                                        val key = "${profile.id}::${normalizedVariant?.lowercase().orEmpty()}"
                                        val alreadyAdded = key in existingKeys
                                        val chipLabel = variant ?: "默认模型"
                                        RuntimeFilterChip(
                                            selected = alreadyAdded,
                                            onClick = {
                                                if (!alreadyAdded) {
                                                    onAdd(profile.id, normalizedVariant)
                                                }
                                            },
                                            shape = RuntimeTheme.shapes.small,
                                            label = {
                                                Text(
                                                    if (alreadyAdded) "$chipLabel（已加入）" else "+ $chipLabel",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(onClick = onDismiss) {
                Text("完成")
            }
        },
    )
}
