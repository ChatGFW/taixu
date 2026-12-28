package top.wkbin.taixu.ui.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import top.wkbin.taixu.core.model.ToolImageRef
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.miuix.RuntimeTheme

/**
 * 在 chat 中展示某次 mcp__browser__* 调用的产物（最常见：截图）。
 * 提供给 `feature/chat/.../ChatToolCards` 复用。
 */
@Composable
fun BrowserActionCard(
    title: String,
    subtitle: String,
    imageRef: ToolImageRef?,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val model = remember(imageRef) {
        imageRef?.let { ImageRequest.Builder(ctx).data(it.uri).build() }
    }
    RuntimeCard(
        modifier = modifier.padding(vertical = 4.dp),
        containerColor = RuntimeTheme.colorScheme.surfaceContainerLow,
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                title,
                style = RuntimeTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = RuntimeTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = imageRef?.caption,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .height(168.dp)
                        .squircleClip(10.dp),
                )
            }
        }
    }
}

