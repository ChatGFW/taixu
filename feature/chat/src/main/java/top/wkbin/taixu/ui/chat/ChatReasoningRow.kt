package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.harness.session.MessageVariantSwitcher

/** 独立的思考行：只含思考、周围没有工具调用时原地渲染；空正文候选仍保留切换入口。 */
@Composable
internal fun ReasoningRow(item: ChatRenderItem.ReasoningItem, defaultExpanded: Boolean, live: Boolean,
    autoTranslate: Boolean, onNavigateToSettings: (() -> Unit)?,
    variantSwitcher: MessageVariantSwitcher? = null, onSwitchVariant: (String) -> Unit = {},
    showSwitcher: Boolean = true) {
    Column {
        ThinkingBlock(
            id = item.messageId,
            reasoning = item.reasoning,
            defaultExpanded = defaultExpanded,
            live = live,
            durationMs = item.durationMs,
            autoTranslate = autoTranslate,
            onNavigateToSettings = onNavigateToSettings,
        )
        if (showSwitcher) variantSwitcher?.let { sw ->
            Row(Modifier.fillMaxWidth().padding(top = 2.dp)) { MessageVariantSwitcherRow(sw, onSwitchVariant) }
        }
    }
}
