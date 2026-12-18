package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.session.MessageVariantSwitcher

internal fun renderedAssistantTextIds(renderItems: List<ChatRenderItem>): Set<String> =
    renderItems.mapNotNullTo(HashSet()) { item ->
        ((item as? ChatRenderItem.MessageItem)?.message as? AssistantText)?.id
    }

internal fun toolStepsVariantSwitcher(
    item: ToolStepsItem,
    variants: Map<String, MessageVariantSwitcher>,
    renderedAssistantIds: Set<String>,
): MessageVariantSwitcher? = item.steps.firstNotNullOfOrNull { step ->
    val id = step.stepId ?: return@firstNotNullOfOrNull null
    if (step is ChatRenderItem.ReasoningItem && id in renderedAssistantIds) null else variants[id]
}

/**
 * LazyColumn 项 key：普通消息用原始 stableKey；
 * 参与多候选切换的用户消息/助手回复/思考过程改用逻辑槽位 key，
 * 切换候选换了底层 entry id 时仍复用同一卡片组合，避免回复消息重建闪动。
 */
internal fun renderItemKey(
    item: ChatRenderItem,
    variants: Map<String, MessageVariantSwitcher>,
    renderedAssistantIds: Set<String> = emptySet(),
): String = when (item) {
    is ChatRenderItem.MessageItem -> {
        val switcher = variants[item.message.id]
        when {
            switcher == null -> item.stableKey
            item.message is UserMessage -> "variant_user_${switcher.slotId}"
            item.message is AssistantText -> "variant_answer_${canonicalAnchor(switcher.slotId, variants)}"
            else -> item.stableKey
        }
    }
    is ChatRenderItem.ReasoningItem -> {
        val switcher = variants[item.messageId]
        if (switcher != null) "variant_reasoning_${canonicalAnchor(switcher.slotId, variants)}" else item.stableKey
    }
    is ToolStepsItem -> {
        val switcher = toolStepsVariantSwitcher(item, variants, renderedAssistantIds)
        if (switcher != null) "variant_steps_${canonicalAnchor(switcher.slotId, variants)}" else item.stableKey
    }
    else -> item.stableKey
}

private fun canonicalAnchor(slotId: String, variants: Map<String, MessageVariantSwitcher>): String =
    variants[slotId]?.let { "slot_${it.slotId}" } ?: slotId
