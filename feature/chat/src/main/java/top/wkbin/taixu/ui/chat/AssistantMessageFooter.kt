package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.session.MessageVariantSwitcher
import top.wkbin.taixu.ui.components.*
import top.wkbin.taixu.ui.miuix.RuntimeTheme

@Composable
internal fun AssistantMessageFooter(message: AssistantText, prominent: Boolean, showRegenerate: Boolean,
    onRegenerate: () -> Unit, onCreateBranch: () -> Unit, onCopy: () -> Unit,
    variantSwitcher: MessageVariantSwitcher? = null, onSwitchVariant: (String) -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = if (prominent) 4.dp else 0.dp)) {
        AssistantNerdLine(message)
        Row(Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RuntimeIconButton(onClick = onCopy, modifier = Modifier.size(32.dp),
                contentDescription = stringResource(R.string.chat_copy)) {
                RuntimeIcon(RuntimeIconName.Copy, Modifier.size(16.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
            }
            RuntimeIconButton(onClick = onCreateBranch, modifier = Modifier.size(32.dp),
                contentDescription = stringResource(R.string.chat_branch_from_here)) {
                RuntimeIcon(RuntimeIconName.GitBranch, Modifier.size(16.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
            }
            if (LocalMessageSpeech.current != null && message.text.isNotBlank()) {
                val speech = LocalMessageSpeech.current
                val speaking = speech?.speakingMessageId == message.id
                RuntimeIconButton(
                    onClick = { speech?.toggle(message.id, speechText(message.text)) },
                    modifier = Modifier.size(32.dp),
                    contentDescription = stringResource(
                        if (speaking) R.string.chat_message_speech_stop else R.string.chat_message_speech_play,
                    ),
                ) {
                    if (speaking) {
                        SpeakingWaveIcon(Modifier.size(18.dp), RuntimeTheme.colorScheme.primary)
                    } else {
                        RuntimeIcon(RuntimeIconName.VolumeOn, Modifier.size(18.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (prominent) {
                if (showRegenerate) RuntimeIconButton(onClick = onRegenerate, modifier = Modifier.size(32.dp),
                    contentDescription = stringResource(R.string.chat_regenerate)) {
                    RuntimeIcon(RuntimeIconName.Refresh, Modifier.size(16.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
                }
                MessageFeedbackAction(message.id)
            }
        }
        if (variantSwitcher != null) {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                MessageVariantSwitcherRow(variantSwitcher, onSwitchVariant)
            }
        }
    }
}
