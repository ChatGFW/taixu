package top.wkbin.taixu.navigation

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * 从系统 `ACTION_SEND` / `ACTION_SEND_MULTIPLE` Intent 中提取分享的文本、图片与截图 URI。
 */
object ShareIntentExtractor {
    data class SharedImagePayload(
        val uris: List<Uri>,
        val caption: String?,
    )

    fun extractSharedText(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        if (intent.type != "text/plain") return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf(String::isNotBlank)
    }

    fun extractSharedImages(intent: Intent?): SharedImagePayload? {
        if (intent == null) return null
        val action = intent.action ?: return null
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null
        val mime = intent.type?.trim()?.lowercase()
        if (mime != null && !mime.startsWith("image/") && mime != "*/*") return null

        val collected = LinkedHashSet<Uri>()
        if (action == Intent.ACTION_SEND) {
            extractSingleStream(intent)?.let { collected += it }
        } else {
            extractMultipleStreams(intent).forEach { collected += it }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { collected += it }
            }
        }
        val uris = collected.take(ShareImagePreparer.MAX_IMAGES_PER_SHARE)
        if (uris.isEmpty()) return null
        // 当 MIME 为通配 */* 时仅当首个 URI 在 ClipData/EXTRA_STREAM 中未携带明显非图片声明，由后端二次校 MIME
        val caption = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf(String::isNotBlank)
        return SharedImagePayload(uris = uris, caption = caption)
    }

    @Suppress("DEPRECATION")
    private fun extractSingleStream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    @Suppress("DEPRECATION")
    private fun extractMultipleStreams(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
}
