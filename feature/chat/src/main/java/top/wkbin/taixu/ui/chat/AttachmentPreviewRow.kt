package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.ImageAttachmentCard
import top.wkbin.taixu.ui.components.LocalImageGalleryDialog
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.attachmentIndexLabel
import top.wkbin.taixu.ui.components.horizontalEdgeFade
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.wkbin.taixu.ui.miuix.minimumInteractiveComponentSize
import top.wkbin.taixu.ui.theme.semanticColors
import top.yukonga.miuix.kmp.basic.Text

/**
 * 待发送附件预览栏。
 *
 * 图片附件：长方形预览卡（右上角「图一」+ 圆形移除按钮、左下角文件大小），点卡片全屏查看；
 * 文档附件：保留紧凑胶囊，不显示多余信息。
 */
@Composable
fun AttachmentPreviewRow(
    attachments: List<ChatAttachment>,
    onRemove: (ChatAttachment) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return

    // 全屏预览的图片来源：已落盘的宿主副本优先，回退原始 uri；多张时支持左右滑动
    val previewModels = remember(attachments) {
        attachments.mapNotNull { it.previewModel() }
    }
    var previewingIndex by remember(attachments) { mutableStateOf<Int?>(null) }
    val rowListState = rememberLazyListState()

    LazyRow(
        state = rowListState,
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp).horizontalEdgeFade(rowListState),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(attachments, key = { _, item -> item.id }) { index, item ->
            val previewModel = remember(item.id, item.hostFilePath) { item.previewModel() }
            // 索引标签只数图片：文档附件不占号，重复图也按各自出现顺序计数
            val imageIndex = if (previewModel != null) {
                attachments.subList(0, index).count { it.previewModel() != null }
            } else {
                -1
            }
            if (previewModel != null) {
                ImageAttachmentCard(
                    model = previewModel,
                    cacheKey = "chat-attachment-${item.id}",
                    label = attachmentIndexLabel(imageIndex.coerceAtLeast(0)),
                    sizeText = AttachmentHelper.formatFileSize(item.sizeBytes),
                    removeContentDescription = item.name,
                    onRemove = { onRemove(item) },
                    onClick = { previewingIndex = imageIndex.coerceAtLeast(0) },
                    contentDescription = item.name,
                )
            } else {
                DocumentAttachmentChip(item = item, onRemove = { onRemove(item) })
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

@Composable
private fun DocumentAttachmentChip(
    item: ChatAttachment,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RuntimeTheme.shapes.small,
        color = RuntimeTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.8.dp, RuntimeTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(semanticColors().success.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                RuntimeIcon(
                    name = RuntimeIconName.Attach,
                    modifier = Modifier.size(13.dp),
                    tint = semanticColors().success,
                )
            }

            Text(
                text = listOfNotNull(item.name, item.documentNotice).joinToString(" · "),
                style = RuntimeTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = RuntimeTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )

            val removeLabel = stringResource(R.string.chat_remove_attachment)
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onRemove)
                    .semantics { contentDescription = removeLabel },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(RuntimeTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    RuntimeIcon(
                        name = RuntimeIconName.Close,
                        modifier = Modifier.size(10.dp),
                        tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
