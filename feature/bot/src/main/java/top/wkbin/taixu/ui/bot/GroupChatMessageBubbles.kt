package top.wkbin.taixu.ui.bot

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.ImageAttachmentCard
import top.wkbin.taixu.ui.components.LocalImageGalleryDialog
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.attachmentIndexLabel
import top.wkbin.taixu.ui.components.resolveImageModel

private val AvatarSize = 24.dp
private val GroupGap = 2.dp

@Composable
internal fun GroupMessageRow(
    message: GroupMessage,
    bot: Bot?,
    firstInGroup: Boolean,
    lastInGroup: Boolean,
    onOpenBot: (String) -> Unit,
    onQuickReply: ((String) -> Unit)? = null,
) {
    when (message.senderType) {
        GroupSenderType.USER -> UserMessageBubble(message, firstInGroup, lastInGroup)
        GroupSenderType.BOT ->
            BotMessageBubble(message, bot, firstInGroup, lastInGroup, onOpenBot, onQuickReply)
        GroupSenderType.SYSTEM -> SystemNotice(message)
    }
}

@Composable
internal fun TimeSeparator(label: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = RuntimeTheme.typography.labelSmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BotMessageBubble(
    message: GroupMessage,
    bot: Bot?,
    firstInGroup: Boolean,
    lastInGroup: Boolean,
    onOpenBot: (String) -> Unit,
    onQuickReply: ((String) -> Unit)? = null,
) {
    val role = bot?.role.orEmpty()
    val botId = bot?.id
    Column(Modifier.fillMaxWidth().widthIn(max = 680.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (firstInGroup) Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BotAvatar(seed = bot?.avatarSeed ?: message.senderName, colorHex = bot?.colorHex ?: "#3D5AFE",
                size = AvatarSize, active = message.isStreaming,
                modifier = if (botId != null) Modifier.clickable { onOpenBot(botId) } else Modifier)
            Text(bot?.name ?: message.senderName, style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium, color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).then(if (botId != null) Modifier.clickable { onOpenBot(botId) } else Modifier))
            if (bot?.isMainBot == true) MainBadge()
            if (role.isNotBlank()) Text(role, style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        Column(verticalArrangement = Arrangement.spacedBy(GroupGap)) {
            if (message.reasoning.isNotBlank() || (message.isStreaming && !message.contentText.hasText && message.steps.isEmpty())) {
                GroupReasoningPanel(message.id, message.reasoning,
                    message.isStreaming && !message.contentText.hasText && message.steps.none { it.success == null },
                    waiting = message.reasoning.isBlank(), startedAtMs = message.timestamp)
            }
            GroupToolCallPanel(message.id, message.steps, message.isStreaming)
            val richViews = androidx.compose.runtime.remember(message.id, message.content, message.steps) {
                extractBotRichViews(message)
            }
            richViews.views.forEach { viewPayload ->
                BotRichViewCard(
                    payload = viewPayload,
                    onQuickReply = onQuickReply,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            if (richViews.cleanedText.isNotBlank() || (!message.isStreaming && message.steps.isEmpty() && richViews.views.isEmpty())) {
                MessageBubble(message, botShape(firstInGroup, lastInGroup), cleanedTextOverride = richViews.cleanedText)
            }
        }
    }
}

@Composable
private fun MainBadge() {
    Surface(color = RuntimeTheme.colorScheme.primary.copy(alpha = 0.12f), shape = CircleShape) {
        Text(
            text = stringResource(R.string.fbot_main_bot),
            style = RuntimeTheme.typography.labelSmall,
            color = RuntimeTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun MessageBubble(message: GroupMessage, shape: Shape, cleanedTextOverride: String? = null) {
    val content = message.contentText
    val displayStr = cleanedTextOverride ?: content.toString()
    when {
        content.startsWith("❌") -> Surface(
            color = RuntimeTheme.colorScheme.errorContainer,
            shape = shape,
            modifier = Modifier.widthIn(max = 600.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ExpandableGroupText(
                    messageId = message.id, text = content.toString(), streaming = message.isStreaming, markdown = false,
                    color = RuntimeTheme.colorScheme.onErrorContainer,
                )
            }
        }
        content.startsWith("⏳") -> Row(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RuntimeIcon(RuntimeIconName.Sparkles, Modifier.size(14.dp), RuntimeTheme.colorScheme.onSurface)
            Text(
                text = content.toString().removePrefix("⏳").trim(),
                style = RuntimeTheme.typography.labelMedium,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
        content.startsWith("💭") -> GroupReasoningPanel(
            message.id, content.toString().removePrefix("💭").trim(), message.isStreaming,
        )
        else -> Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cleanedTextOverride != null) {
                if (displayStr.isNotBlank()) ExpandableGroupText(message.id, displayStr, message.isStreaming)
            } else {
                ExpandableGroupText(message.id, content, message.isStreaming)
            }
            AttachmentChips(message.attachments, RuntimeTheme.colorScheme.onSurfaceVariant)
            if (message.isStreaming) TypingDots(RuntimeTheme.colorScheme.onSurfaceVariant)
            else if (displayStr.isNotBlank()) GroupMessageActions(message)
        }
    }
}

@Composable
private fun UserMessageBubble(
    message: GroupMessage,
    firstInGroup: Boolean,
    lastInGroup: Boolean,
) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(GroupGap),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = RuntimeTheme.colorScheme.primaryContainer,
                shape = userShape(firstInGroup, lastInGroup),
                modifier = Modifier
                    .widthIn(max = maxWidth * 0.86f)
                    .pointerInput(message.content) {
                        detectTapGestures(
                            onLongPress = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText("taixu-group-message", message.content)),
                                    )
                                    Toast.makeText(context, context.getString(R.string.fbot_copied), Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (message.content.isNotBlank()) {
                        Text(
                            text = message.content,
                            style = RuntimeTheme.typography.bodyMedium,
                            color = RuntimeTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    UserAttachmentImages(message.id, message.attachments)
                    AttachmentChips(
                        attachments = message.attachments.filterNot { it.isImageAttachment() },
                        tint = RuntimeTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemNotice(message: GroupMessage) {
    val content = message.content.trim()
    val warning = content.startsWith("⚠️") || content.startsWith("❌")
    val icon = if (warning) RuntimeIconName.Alert else RuntimeIconName.Info
    val tint = if (warning) RuntimeTheme.colorScheme.error else RuntimeTheme.colorScheme.onSurface
    Surface(
        color = RuntimeTheme.colorScheme.surfaceContainerLow,
        shape = RuntimeTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RuntimeIcon(icon, Modifier.size(16.dp), tint)
            ExpandableGroupText(
                messageId = message.id,
                text = content.removePrefix("⚠️").removePrefix("❌").trimStart(),
                streaming = message.isStreaming,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 同组消息只保留外侧圆角，内部用小圆角拼接，贴近参考实现的气泡分组。 */
private fun botShape(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) 12.dp else 4.dp,
    topEnd = 12.dp,
    bottomEnd = 12.dp,
    bottomStart = if (last) 12.dp else 4.dp,
)

private fun userShape(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = 16.dp,
    topEnd = if (first) 16.dp else 4.dp,
    bottomEnd = if (last) 16.dp else 4.dp,
    bottomStart = 16.dp,
)

/** 用户消息里的图片附件：长方形预览卡 + 点开全屏；文档附件仍走 [AttachmentChips]。 */
@Composable
private fun UserAttachmentImages(messageId: String, attachments: List<GroupAttachment>) {
    val images = attachments.filter { it.isImageAttachment() }
    if (images.isEmpty()) return
    val previewModels = remember(images) { images.map { resolveImageModel(it.uri) } }
    var previewingIndex by remember(images) { mutableStateOf<Int?>(null) }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        images.forEachIndexed { index, attachment ->
            ImageAttachmentCard(
                model = previewModels[index],
                // cacheKey 必须带 messageId：bot 图片名固定为 image-N.jpg，缺消息 id 会跨消息串图
                cacheKey = "bot-attachment-$messageId-$index",
                label = attachmentIndexLabel(index),
                sizeText = attachment.sizeBytes.takeIf { it > 0 }?.let(::formatBytes),
                onClick = { previewingIndex = index },
                contentDescription = stringResource(R.string.fbot_attachment_preview),
            )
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
