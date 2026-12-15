package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.ModelBadge
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName

/** Common actions occupy one toolbar; the "+" opens the attach sheet (long press for full-screen editor). */
@Composable
internal fun ComposerQuickActions(
    activeModel: AiModelEntity?,
    onOpenModels: () -> Unit,
    onOpenAttachSheet: () -> Unit,
    approvalMode: ApprovalMode,
    onOpenApprovalModes: () -> Unit,
    onOpenFullScreenEditor: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val latestFullScreen by rememberUpdatedState(onOpenFullScreenEditor)
    Row(verticalAlignment = Alignment.CenterVertically) {
        RuntimeIconButton(
            onClick = onOpenAttachSheet,
            modifier = Modifier.size(ComposerActionSize).pointerInput(Unit) {
                detectTapGestures(onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    latestFullScreen()
                })
            },
            contentDescription = stringResource(R.string.chat_add_attachment),
        ) {
            RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
        }
        RuntimeIconButton(
            onClick = onOpenModels,
            modifier = Modifier.size(ComposerActionSize),
            contentDescription = stringResource(R.string.chat_select_model),
        ) {
            ModelBadge(
                modelId = activeModel?.model,
                providerIdOrName = activeModel?.provider.orEmpty(),
                size = 22.dp,
            )
        }
        val modeLabel = stringResource(when (approvalMode) {
            ApprovalMode.FULL_ACCESS -> R.string.chat_approval_full_access
            ApprovalMode.ASSISTED -> R.string.chat_approval_assisted
            ApprovalMode.REQUEST -> R.string.chat_approval_request
        })
        val modeColor = when (approvalMode) {
            ApprovalMode.FULL_ACCESS -> RuntimeTheme.colorScheme.error
            ApprovalMode.ASSISTED -> RuntimeTheme.colorScheme.primary
            ApprovalMode.REQUEST -> RuntimeTheme.colorScheme.onSurfaceVariant
        }
        RuntimeIconButton(
            onClick = onOpenApprovalModes,
            modifier = Modifier.size(ComposerActionSize),
            contentDescription = modeLabel,
        ) {
            RuntimeIcon(RuntimeIconName.Shield, Modifier.size(20.dp), modeColor)
        }
    }
}
