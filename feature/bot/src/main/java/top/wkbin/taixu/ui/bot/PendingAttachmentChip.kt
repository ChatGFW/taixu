package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.ImageAttachmentCard
import top.wkbin.taixu.ui.components.resolveImageModel

/**
 * 群聊/bot 待发图片附件卡：长方形预览 + 右上角「图一」标签与圆形移除按钮 + 左下角大小。
 *
 * 点卡片 = 全屏看图，点右上角圆叉 = 移除，两者不再抢同一个点击区域。
 */
@Composable
internal fun PendingImageAttachmentChip(
    attachment: GroupAttachment,
    label: String,
    onRemove: () -> Unit,
    onPreview: () -> Unit,
) {
    val removeLabel = stringResource(R.string.fbot_remove_attachment)
    ImageAttachmentCard(
        model = resolveImageModel(attachment.uri),
        cacheKey = "pending-attachment-${attachment.uri.hashCode()}",
        label = label,
        sizeText = formatBytes(attachment.sizeBytes),
        removeContentDescription = "$removeLabel ${attachment.name}",
        onRemove = onRemove,
        onClick = onPreview,
        contentDescription = attachment.name,
    )
}
