package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelFallbackPolicy
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ModelGroupCard(
    group: ModelGroup,
    modelsById: Map<String, AiModelEntity>,
    onEdit: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit,
) {
    val chainSummary = remember(group.members, modelsById) {
        val labels = group.members.filter { it.enabled }.mapNotNull { member ->
            val entity = modelsById[member.modelId] ?: return@mapNotNull null
            val concrete = member.modelVariant?.takeIf { it.isNotBlank() }
                ?: entity.model.substringBefore(',').trim()
            if (concrete.isNotBlank() && !entity.name.equals(concrete, ignoreCase = true)) {
                "${entity.name}($concrete)"
            } else {
                entity.name.ifBlank { concrete }
            }
        }
        if (labels.isEmpty()) "暂无可用成员（请点击编辑补充）"
        else labels.joinToString(" → ")
    }
    val policyText = when (group.fallbackPolicy) {
        ModelFallbackPolicy.RETRYABLE_FAILURES -> "限流/额度/超时自动降级"
        ModelFallbackPolicy.ANY_ERROR -> "任意远端错误均降级"
    }
    val enabledCount = group.members.count { it.enabled && it.modelId in modelsById }

    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        borderColor = if (group.isActive) RuntimeTheme.colorScheme.primary else Color.Transparent,
        shape = RuntimeTheme.shapes.medium,
        contentPadding = PaddingValues(0.dp),
    ) {
        BasicComponent(
            startAction = {
                Box(Modifier.padding(end = 12.dp)) {
                    RuntimeIcon(
                        RuntimeIconName.Hub,
                        Modifier.size(28.dp),
                        tint = if (group.isActive) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            endActions = {
                RuntimeIconMenu(
                    entries = listOf(
                        DropdownEntry(
                            items = buildList {
                                add(DropdownItem(text = "编辑模型组", icon = { mod -> RuntimeIcon(RuntimeIconName.Edit, mod) }, onClick = onEdit))
                                if (!group.isActive && enabledCount > 0) {
                                    add(DropdownItem(text = "设为全局默认", icon = { mod -> RuntimeIcon(RuntimeIconName.Check, mod) }, onClick = onActivate))
                                }
                                add(DropdownItem(text = "删除模型组", icon = { mod -> RuntimeIcon(RuntimeIconName.Trash, mod, RuntimeTheme.colorScheme.error) }, onClick = onDelete))
                            },
                        ),
                    ),
                    modifier = Modifier.size(40.dp),
                ) {
                    RuntimeIcon(RuntimeIconName.More, Modifier.size(20.dp))
                }
            },
            bottomAction = if (!group.isActive && enabledCount > 0) {
                {
                    RuntimeActionRow {
                        RuntimeFilledTonalButton(onActivate) { Text("设为默认") }
                    }
                }
            } else {
                null
            },
            onClick = onEdit,
        ) {
            Text(
                group.name,
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                chainSummary,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (group.isActive) StatusBadge("全局默认")
                Text(
                    "$enabledCount 个有效节点 · $policyText",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (group.description.isNotBlank()) {
                Text(
                    group.description,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
