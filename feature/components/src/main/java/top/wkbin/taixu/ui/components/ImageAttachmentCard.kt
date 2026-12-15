package top.wkbin.taixu.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import coil3.request.ImageRequest
import coil3.compose.AsyncImage
import top.wkbin.taixu.feature.components.R
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/** 待发图片卡片的默认尺寸：竖版长方形，接近草图比例。 */
val ATTACHMENT_IMAGE_CARD_WIDTH: Dp = 104.dp
val ATTACHMENT_IMAGE_CARD_HEIGHT: Dp = 132.dp

/**
 * 传给模型的图片序号标签：1 → 图一、2 → 图二……便于用户在描述里直接引用。
 * 与挂载说明里的「1.」「2.」顺序一一对应；文案走资源，英文环境退化为 Image 1。
 */
@Composable
fun attachmentIndexLabel(index: Int): String {
    val numeral = if (isChineseLocale()) chineseNumeral(index + 1) else (index + 1).toString()
    return stringResource(R.string.components_attachment_index_label, numeral)
}

@Composable
private fun isChineseLocale(): Boolean {
    val locales = LocalConfiguration.current.locales
    return locales.size() > 0 && locales.get(0).language == "zh"
}

private fun chineseNumeral(value: Int): String {
    val digits = "零一二三四五六七八九"
    return when {
        value <= 0 -> value.toString()
        value <= 10 -> if (value == 10) "十" else digits[value].toString()
        value < 20 -> "十" + digits[value - 10]
        value < 100 -> buildString {
            append(digits[value / 10]).append('十')
            if (value % 10 != 0) append(digits[value % 10])
        }
        else -> value.toString()
    }
}

/**
 * 图片附件长方形预览卡：图片铺满卡片，**左上角**「图一」标签、**右上角**圆形移除按钮、**左下角**文件大小。
 *
 * 移除按钮颜色跟随主题（亮色白底黑叉 / 暗色黑底白叉 + 浅描边），避免暗色下白点刺眼。
 */
@Composable
fun ImageAttachmentCard(
    model: Any,
    /** 稳定的缓存键（例如 messageId+index）：避免把 base64/data URI 当 key，列表复用时会串图。 */
    cacheKey: String? = null,
    modifier: Modifier = Modifier,
    label: String? = null,
    sizeText: String? = null,
    removeContentDescription: String? = null,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    contentDescription: String? = null,
    width: Dp = ATTACHMENT_IMAGE_CARD_WIDTH,
    height: Dp = ATTACHMENT_IMAGE_CARD_HEIGHT,
    shape: Shape = RuntimeTheme.shapes.medium,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // 按卡片实际像素尺寸采样，避免长列表按原图全量解码
    val pxWidth = with(density) { width.roundToPx() }.coerceAtLeast(1)
    val pxHeight = with(density) { height.roundToPx() }.coerceAtLeast(1)
    val request = remember(model, cacheKey, pxWidth, pxHeight) {
        ImageRequest.Builder(context)
            .data(model)
            .size(pxWidth, pxHeight)
            .apply {
                cacheKey?.let {
                    memoryCacheKey(it)
                    diskCacheKey(it)
                }
            }
            .build()
    }
    val cardModifier = modifier
        .size(width, height)
        .clip(shape)
        .background(RuntimeTheme.colorScheme.surfaceContainerHigh)
        .then(
            if (onClick != null || onLongPress != null) {
                Modifier.pointerInput(model, onClick, onLongPress) {
                    detectTapGestures(
                        onTap = { onClick?.invoke() },
                        onLongPress = { onLongPress?.invoke() },
                    )
                }
            } else {
                Modifier
            },
        )

    Box(modifier = cardModifier) {
        // 兜底图标先画，图片解码成功后覆盖；失败时露出
        RuntimeIcon(
            name = RuntimeIconName.Image,
            modifier = Modifier.align(Alignment.Center).size(20.dp),
            tint = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        label?.let {
            Text(
                text = it,
                style = RuntimeTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }

        if (onRemove != null) {
            RuntimeRoundIconButton(
                icon = RuntimeIconName.Close,
                contentDescription = removeContentDescription.orEmpty(),
                onClick = onRemove,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                size = 26.dp,
            )
        }

        sizeText?.let {
            Text(
                text = it,
                style = RuntimeTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}
