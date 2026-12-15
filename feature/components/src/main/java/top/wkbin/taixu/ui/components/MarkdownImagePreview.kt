package top.wkbin.taixu.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.wkbin.taixu.core.markdown.MdRemoteMedia
import top.wkbin.taixu.feature.components.R
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator as CircularProgressIndicator

/**
 * Full-screen generated-image viewer with pinch zoom, pan, and Save As support.
 *
 * 手势/下拉关闭/加载态统一交给 [ZoomableImageViewer]，这里只负责媒体源解析与「保存到相册」。
 */
@Composable
internal fun ImagePreviewDialog(block: MdRemoteMedia, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostRoots = LocalSandboxHostRoots.current
    val mediaModel = remember(block.url, hostRoots) { resolveMediaSource(block.url, hostRoots) }
    val mimeType = remember(block.url) { imageMimeType(block.url) }
    var saving by remember(block.url) { mutableStateOf(false) }

    ZoomableImageViewer(
        request = remember(mediaModel) { imageRequest(context, mediaModel) },
        stateKey = block.url,
        contentDescription = block.description.ifBlank {
            stringResource(R.string.components_md_image_preview)
        },
        onDismiss = onDismiss,
        // 生成图默认露出顶栏，否则「保存」入口太隐蔽
        initialChromeVisible = true,
    ) {
        RuntimeRoundIconButton(
            onClick = {
                if (!saving) scope.launch {
                    saving = true
                    val saved = withContext(Dispatchers.IO) {
                        saveImageToGallery(context, mediaModel, mimeType)
                    }
                    saving = false
                    Toast.makeText(
                        context,
                        context.getString(
                            if (saved) R.string.components_md_image_saved else R.string.components_md_image_save_failed,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            contentDescription = stringResource(R.string.components_md_save_image),
        ) {
            if (saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = RuntimeTheme.colorScheme.onSurface,
                )
            } else {
                RuntimeIcon(
                    name = RuntimeIconName.Download,
                    modifier = Modifier.size(18.dp),
                    tint = RuntimeTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
