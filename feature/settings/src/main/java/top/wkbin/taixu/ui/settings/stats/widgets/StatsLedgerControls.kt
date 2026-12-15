package top.wkbin.taixu.ui.settings.stats.widgets

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.core.model.StatsLedgerGroupDim
import top.wkbin.taixu.core.model.StatsLedgerScopeDim
import top.wkbin.taixu.core.model.StatsLedgerScopeOption
import top.wkbin.taixu.core.model.StatsLedgerScopeOptions
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.horizontalEdgeFade

/**
 * 作用域控件组：上面的「维度」是大控件，下面的「取值」是小部件，两者是父子关系
 * ——选完维度才出现取值胶囊，没选维度时下面整行不占位。
 *
 * 取值列表**恒按未限定口径**统计（由仓库保证），否则选中一项后其余胶囊会消失、切不回去。
 */
@Composable
fun LedgerScopeControls(
    scopeDim: StatsLedgerScopeDim,
    scopeValue: String?,
    options: StatsLedgerScopeOptions,
    onScopeChange: (StatsLedgerScopeDim, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        val scopeDimScroll = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalEdgeFade(scopeDimScroll)
                .horizontalScroll(scopeDimScroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (dim in LEDGER_SCOPE_DIMS) {
                val selected = dim == scopeDim
                RuntimeFilterChip(
                    selected = selected,
                    onClick = { onScopeChange(dim, null) },
                    label = {
                        Text(
                            text = ledgerScopeDimLabel(dim),
                            style = RuntimeTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            ),
                        )
                    },
                )
            }
        }

        val values = ledgerScopeValuesOf(options, scopeDim)
        if (values.isNotEmpty()) {
            val scopeValueScroll = rememberScrollState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .horizontalEdgeFade(scopeValueScroll)
                    .horizontalScroll(scopeValueScroll),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in values) {
                    val selected = option.id == scopeValue
                    RuntimeFilterChip(
                        selected = selected,
                        onClick = { onScopeChange(scopeDim, option.id) },
                        label = {
                            Text(
                                text = option.label,
                                style = RuntimeTheme.typography.bodySmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

/**
 * 分组方式控件。与作用域正交：作用域决定"数字属于谁"，这里决定"同一批数字怎么拆"。
 * 三种分组在快照里已预计算，所以切换它不需要重新查库。
 */
@Composable
fun LedgerGroupControls(
    groupDim: StatsLedgerGroupDim,
    onGroupChange: (StatsLedgerGroupDim) -> Unit,
    modifier: Modifier = Modifier,
) {
    val groupScroll = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalEdgeFade(groupScroll)
            .horizontalScroll(groupScroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (dim in LEDGER_GROUP_DIMS) {
            val selected = dim == groupDim
            RuntimeFilterChip(
                selected = selected,
                onClick = { onGroupChange(dim) },
                label = {
                    Text(
                        text = ledgerGroupDimLabel(dim),
                        style = RuntimeTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        ),
                    )
                },
            )
        }
    }
}

/** Bot 维度经 sessionId→botId 三路映射聚合；工具维度**故意不做**（账本没落工具名）。 */
private val LEDGER_SCOPE_DIMS = listOf(
    StatsLedgerScopeDim.ALL,
    StatsLedgerScopeDim.MODEL,
    StatsLedgerScopeDim.PROVIDER,
    StatsLedgerScopeDim.SESSION,
    StatsLedgerScopeDim.BOT,
)

private val LEDGER_GROUP_DIMS = listOf(
    StatsLedgerGroupDim.MODEL,
    StatsLedgerGroupDim.PROVIDER,
    StatsLedgerGroupDim.SESSION,
    StatsLedgerGroupDim.BOT,
)

private fun ledgerScopeDimLabel(dim: StatsLedgerScopeDim): String = when (dim) {
    StatsLedgerScopeDim.ALL -> "整体"
    StatsLedgerScopeDim.MODEL -> "按模型"
    StatsLedgerScopeDim.PROVIDER -> "按供应商"
    StatsLedgerScopeDim.SESSION -> "按会话"
    StatsLedgerScopeDim.BOT -> "按 Bot"
}

internal fun ledgerGroupDimLabel(dim: StatsLedgerGroupDim): String = when (dim) {
    StatsLedgerGroupDim.MODEL -> "模型"
    StatsLedgerGroupDim.PROVIDER -> "供应商"
    StatsLedgerGroupDim.SESSION -> "会话"
    StatsLedgerGroupDim.BOT -> "Bot"
}

internal fun ledgerScopeValuesOf(
    options: StatsLedgerScopeOptions,
    dim: StatsLedgerScopeDim,
): List<StatsLedgerScopeOption> = when (dim) {
    StatsLedgerScopeDim.ALL -> emptyList()
    StatsLedgerScopeDim.MODEL -> options.models
    StatsLedgerScopeDim.PROVIDER -> options.providers
    StatsLedgerScopeDim.SESSION -> options.sessions
    StatsLedgerScopeDim.BOT -> options.bots
}
