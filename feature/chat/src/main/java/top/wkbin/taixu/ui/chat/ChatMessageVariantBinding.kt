package top.wkbin.taixu.ui.chat

import kotlinx.coroutines.flow.StateFlow
import top.wkbin.taixu.harness.session.MessageVariantSwitcher

internal val ChatViewModel.messageVariants: StateFlow<Map<String, MessageVariantSwitcher>>
    get() = messageActions.messageVariants

internal fun ChatViewModel.switchMessageVariant(rootId: String) = messageActions.switchVariant(rootId)
