package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import top.wkbin.taixu.ui.components.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledIconButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.theme.chatReadingTypography
@Composable
internal fun GroupChatComposer(
    members: List<Bot>,
    value: TextFieldValue,
    attachments: List<GroupAttachment>,
    sending: Boolean,
    busy: Boolean,
    stopping: Boolean,
    onValueChange: (TextFieldValue) -> Unit,
    onMention: (String) -> Unit,
    onAttach: () -> Unit,
    onRemoveAttachment: (GroupAttachment) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenConnectors: (() -> Unit)? = null,
) {
    val mention = activeGroupMention(value)
    val candidates = if (mention == null) emptyList() else members.filter {
        it.name.contains(mention.query, ignoreCase = true) || it.role.contains(mention.query, ignoreCase = true)
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
        var previewingIndex by remember(attachments) { mutableStateOf<Int?>(null) }
        val imageAttachments = remember(attachments) { attachments.filter { it.isImageAttachment() } }
        // 模型解析只做一次：附件列表不变时不重复解码 base64
        val previewModels = remember(imageAttachments) { imageAttachments.map { resolveImageModel(it.uri) } }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(runtimeContentPadding(horizontal = 12.dp, top = 8.dp, bottom = 8.dp)),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (mention != null && candidates.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    candidates.forEach { bot ->
                        RuntimeFilterChip(
                            selected = false,
                            onClick = { onMention(bot.name) },
                            label = { Text("@${bot.name}", style = RuntimeTheme.typography.labelMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { BotAvatar(bot, 18.dp) },
                        )
                    }
                }
            }
            if (attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    attachments.forEachIndexed { index, attachment ->
                        if (attachment.isImageAttachment()) {
                            val imageIndex = attachments.subList(0, index).count { it.isImageAttachment() }
                            PendingImageAttachmentChip(
                                attachment = attachment,
                                label = attachmentIndexLabel(imageIndex),
                                onRemove = { onRemoveAttachment(attachment) },
                                onPreview = { previewingIndex = imageIndex },
                            )
                        } else {
                            RuntimeFilterChip(
                                selected = false,
                                onClick = { onRemoveAttachment(attachment) },
                                label = {
                                    Text(
                                        text = attachment.name,
                                        style = RuntimeTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                },
                                leadingIcon = {
                                    RuntimeIcon(RuntimeIconName.Attach, Modifier.size(14.dp))
                                },
                                trailingIcon = {
                                    RuntimeIcon(RuntimeIconName.Close, Modifier.size(14.dp))
                                },
                            )
                        }
                    }
                }
            }
            RuntimeCard(containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
                shape = RuntimeTheme.shapes.large,
                contentPadding = PaddingValues(12.dp)) {
                val composerStyle = chatReadingTypography().composer
                BasicTextField(value = value, onValueChange = onValueChange, maxLines = 5,
                    textStyle = composerStyle.copy(color = RuntimeTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(RuntimeTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp, max = 160.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                    decorationBox = { field ->
                        Box {
                            if (value.text.isEmpty()) Text(
                                stringResource(R.string.fbot_input_hint),
                                style = composerStyle,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                            field()
                        }
                    })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RuntimeIconButton(
                        onClick = onAttach,
                        modifier = Modifier.size(40.dp),
                        contentDescription = stringResource(R.string.fbot_attach),
                    ) {
                        RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
                    }
                    if (onOpenConnectors != null) {
                        RuntimeIconButton(
                            onClick = onOpenConnectors,
                            modifier = Modifier.size(40.dp),
                            contentDescription = "连接器与网页授权",
                        ) {
                            RuntimeIcon(RuntimeIconName.Extension, Modifier.size(19.dp), RuntimeTheme.colorScheme.primary)
                        }
                    }
                    RuntimeTextButton(onClick = {
                        val start = value.selection.min
                        onValueChange(TextFieldValue(value.text.replaceRange(start, value.selection.max, "@"), TextRange(start + 1)))
                    }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(40.dp),
                        enabled = members.isNotEmpty()) { Text("@", style = RuntimeTheme.typography.bodyLarge) }
                    Text(stringResource(if (busy) R.string.fbot_process_composer_busy else R.string.fbot_process_composer_members, members.size),
                        Modifier.weight(1f), style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val hasContent = value.text.isNotBlank() || attachments.isNotEmpty()
                    val canSend = hasContent && !sending && !stopping
                    val showStop = busy && !hasContent
                    val buttonEnabled = if (showStop) !stopping else canSend
                    val buttonColor = when {
                        showStop -> RuntimeTheme.colorScheme.error
                        sending || canSend -> RuntimeTheme.colorScheme.primary
                        else -> RuntimeTheme.colorScheme.surfaceContainerHigh
                    }
                    val contentColor = when {
                        showStop -> RuntimeTheme.colorScheme.onError
                        sending || canSend -> RuntimeTheme.colorScheme.onPrimary
                        else -> RuntimeTheme.colorScheme.onSurfaceVariant
                    }
                    RuntimeFilledIconButton(
                        onClick = if (showStop) onStop else onSend,
                        enabled = buttonEnabled,
                        modifier = Modifier.size(40.dp),
                        containerColor = buttonColor,
                        contentColor = contentColor,
                        contentDescription = stringResource(if (showStop) R.string.fbot_stop else R.string.fbot_send),
                    ) {
                        when {
                            stopping || sending -> RuntimeCircularProgressIndicator(Modifier.size(18.dp), color = contentColor)
                            showStop -> RuntimeIcon(RuntimeIconName.Stop, Modifier.size(20.dp))
                            else -> RuntimeIcon(RuntimeIconName.ArrowUp, Modifier.size(20.dp))
                        }
                    }
                }
            }

            previewingIndex?.let { index ->
                LocalImageGalleryDialog(
                    models = previewModels,
                    initialIndex = index,
                    onDismiss = { previewingIndex = null },
                )
            }
        }
    }
}
