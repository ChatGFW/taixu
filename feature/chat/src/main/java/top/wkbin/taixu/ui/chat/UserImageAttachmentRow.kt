package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.ui.components.ImageAttachmentCard
import top.wkbin.taixu.ui.components.LocalImageGalleryDialog
import top.wkbin.taixu.ui.components.attachmentIndexLabel
import top.wkbin.taixu.ui.components.resolveImageModel
import androidx.compose.ui.res.stringResource

/**
 * 用户消息里的图片行：长方形预览卡（右上角「图一」标签、左下角大小），单击看大图、长按弹原操作菜单。
 *
 * 缩略图解码（含 base64 大图）交给 Coil 在后台按卡片尺寸采样，主线程不碰解码。
 */
@Composable
internal fun UserImageAttachmentRow(
    messageId: String,
    imageUrls: List<String>,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewModels = remember(imageUrls) { imageUrls.map { resolveImageModel(it) } }
    var previewingIndex by remember(imageUrls) { mutableStateOf<Int?>(null) }
    val contentLabel = stringResource(R.string.chat_user_image)

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.padding(bottom = 2.dp),
    ) {
        itemsIndexed(
            items = imageUrls,
            key = { index, _ -> "$messageId:$index" },
        ) { index, imageUrl ->
            val model = remember(imageUrl) { resolveImageModel(imageUrl) }
            ImageAttachmentCard(
                model = model,
                cacheKey = "chat-user-image-$messageId-$index",
                label = attachmentIndexLabel(index),
                contentDescription = contentLabel,
                onClick = { previewingIndex = index },
                onLongPress = onLongPress,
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
