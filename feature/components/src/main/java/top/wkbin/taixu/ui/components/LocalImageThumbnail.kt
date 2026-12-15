package top.wkbin.taixu.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest

import top.wkbin.taixu.ui.miuix.RuntimeTheme
/**
 * 本地/远程图片的统一方形缩略图：输入框待发附件、群聊附件胶囊共用。
 *
 * - 按 [size] 的像素尺寸采样解码，避免大图整幅进内存
 * - [onLongClick] 非空时单击=回调、长按=另一回调（消息气泡「单击看大图 / 长按菜单」）
 * - 解码成功前露出兜底图标，失败时保留底色，不显示碎裂占位
 */
@Composable
fun LocalImageThumbnail(
    model: Any,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    shape: Shape = RuntimeTheme.shapes.small,
    contentDescription: String? = null,
    cacheKey: String? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val request = remember(model, cacheKey, px) {
        ImageRequest.Builder(context)
            .data(model)
            .size(px, px)
            .apply {
                if (cacheKey != null) {
                    memoryCacheKey(cacheKey)
                    diskCacheKey(cacheKey)
                }
            }
            .build()
    }
    val gesturesEnabled = onClick != null || onLongClick != null

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(RuntimeTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (gesturesEnabled) {
                    Modifier.pointerInput(model, onClick, onLongClick) {
                        detectTapGestures(
                            onTap = { onClick?.invoke() },
                            onLongPress = { onLongClick?.invoke() },
                        )
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 兜底图标先画，解码成功后由 AsyncImage 覆盖；加载中/失败时露出
        RuntimeIcon(
            name = RuntimeIconName.Image,
            modifier = Modifier.size(size / 2),
            tint = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
