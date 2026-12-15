package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.setValue

import androidx.compose.runtime.getValue

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.LocalImagePreviewDialog
import top.wkbin.taixu.ui.components.LocalImageThumbnail
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.resolveImageModel

@Composable
internal fun AttachmentChips(
    attachments: List<GroupAttachment>,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return
    val context = LocalContext.current
    // 图片附件优先走内置看图（可缩放/下拉关闭），文档仍交给外部应用打开
    var previewing by remember { mutableStateOf<Any?>(null) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        attachments.forEach { attachment ->
            val imageModel = remember(attachment.uri) {
                if (attachment.isImageAttachment()) resolveImageModel(attachment.uri) else null
            }
            Surface(
                onClick = {
                    when {
                        imageModel != null -> previewing = imageModel
                        // 文档附件可能只有名字（来自模型 prompt 的挂载清单），没有可打开的 URI
                        attachment.uri.isNotBlank() -> openAttachment(context, attachment)
                        else -> Unit
                    }
                },
                shape = RuntimeTheme.shapes.small,
                color = tint.copy(alpha = 0.14f),
                contentColor = tint,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (imageModel != null) {
                        LocalImageThumbnail(model = imageModel, size = 22.dp)
                    } else {
                        RuntimeIcon(RuntimeIconName.Attach, Modifier.size(14.dp))
                    }
                    Text(
                        text = attachment.name,
                        style = RuntimeTheme.typography.labelMedium,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (attachment.sizeBytes > 0) {
                        Text(
                            text = formatBytes(attachment.sizeBytes),
                            style = RuntimeTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }

    previewing?.let { model ->
        LocalImagePreviewDialog(model = model, onDismiss = { previewing = null })
    }
}

private fun openAttachment(context: Context, attachment: GroupAttachment) {
    val uri = runCatching { Uri.parse(attachment.uri) }.getOrNull()
    if (uri == null) {
        Toast.makeText(
            context,
            context.getString(R.string.fbot_attachment_open_failed, attachment.name),
            Toast.LENGTH_SHORT,
        ).show()
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, attachment.mimeType.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(
                context,
                context.getString(R.string.fbot_attachment_open_failed, attachment.name),
                Toast.LENGTH_SHORT,
            ).show()
        }
}

@Composable
internal fun TypingDots(color: Color) {
    val transition = rememberInfiniteTransition(label = "group_typing")
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "typing_phase",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            Box(
                Modifier
                    .size(5.dp)
                    .graphicsLayer {
                        alpha = if (phaseState.value.toInt().coerceAtMost(2) == index) 1f else 0.28f
                    }
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}
