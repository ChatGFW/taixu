package top.wkbin.taixu.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import top.wkbin.taixu.feature.components.R

/**
 * 本地图片来源的全屏看图弹窗（输入框待发附件、消息里的图片附件共用）。
 *
 * 单张入口保留给零散调用点；多张请直接用 [LocalImageGalleryDialog] 以获得左右滑动。
 */
@Composable
fun LocalImagePreviewDialog(
    model: Any,
    contentDescription: String? = null,
    onDismiss: () -> Unit,
) {
    LocalImageGalleryDialog(
        models = listOf(model),
        initialIndex = 0,
        contentDescription = contentDescription
            ?: stringResource(R.string.components_md_image_preview),
        onDismiss = onDismiss,
    )
}
