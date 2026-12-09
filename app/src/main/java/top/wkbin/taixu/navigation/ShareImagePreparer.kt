package top.wkbin.taixu.navigation

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 外部截图 / 相册图片分享暂存与缩放处理器（净室移植自 dsh-Go `ShareImages`）：
 *
 * - 将外部 content:// URI 安全拷贝到应用私有 `cacheDir/shared_images/`，避免持久授权过期失效；
 * - 超过 2560px 长边或非 PNG/JPEG/WebP 格式（如 HEIC）自动降采样并重编码以节省模型视觉 token；
 * - GIF 动图与尺寸合适的高清截图保持原样复制，保留文字清晰度。
 */
object ShareImagePreparer {
    const val MAX_SIDE = 2560
    const val MAX_IMAGES_PER_SHARE = 6
    const val MAX_RAW_BYTES = 25L * 1024L * 1024L
    private const val STALE_AGE_MS = 24L * 60L * 60L * 1000L
    private const val JPEG_QUALITY = 88
    private val KEEP_AS_IS_MIMES = setOf("image/png", "image/jpeg", "image/webp")

    fun fitDimensions(width: Int, height: Int): Pair<Int, Int> {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val longest = max(safeW, safeH)
        if (longest <= MAX_SIDE) return safeW to safeH
        val scale = MAX_SIDE.toDouble() / longest.toDouble()
        return max(1, (safeW * scale).roundToInt()) to max(1, (safeH * scale).roundToInt())
    }

    fun isScalableMime(mime: String?): Boolean {
        val m = mime?.trim()?.lowercase() ?: return false
        return m.startsWith("image/") && m != "image/gif" && !m.startsWith("image/svg")
    }

    fun stageSharedImages(
        context: Context,
        uris: List<Uri>,
        maxCount: Int = MAX_IMAGES_PER_SHARE,
        nowMs: Long = System.currentTimeMillis(),
    ): List<File> {
        if (uris.isEmpty()) return emptyList()
        val cacheRoot = File(context.cacheDir, "shared_images").apply { mkdirs() }
        pruneStaleFiles(cacheRoot, nowMs)
        val canonicalRoot = cacheRoot.canonicalPath + File.separator

        val resolver = context.contentResolver
        val out = ArrayList<File>(maxCount.coerceAtMost(uris.size))
        for (uri in uris.take(maxCount.coerceIn(1, MAX_IMAGES_PER_SHARE))) {
            val staged = runCatching {
                stageSingleImage(resolver, uri, cacheRoot, canonicalRoot)
            }.getOrNull()
            if (staged != null && staged.isFile && staged.length() > 0L) {
                out += staged
            }
        }
        return out
    }

    private fun stageSingleImage(
        resolver: ContentResolver,
        uri: Uri,
        cacheRoot: File,
        canonicalRoot: String,
    ): File? {
        val mime = resolver.getType(uri)?.trim()?.lowercase()
        if (mime != null && !mime.startsWith("image/")) return null

        val prepared = if (isScalableMime(mime) || mime == null) {
            tryRescaleAndReencode(resolver, uri, mime, cacheRoot, canonicalRoot)
        } else {
            null
        }
        if (prepared != null) return prepared

        val ext = extensionForMime(mime)
        val dest = safeTargetFile(cacheRoot, canonicalRoot, ext)
        var completed = false
        return try {
            val stream = resolver.openInputStream(uri) ?: return null
            stream.use { input ->
                copyBounded(input, dest, MAX_RAW_BYTES)
            }
            if (dest.length() == 0L) return null
            completed = true
            dest
        } finally {
            if (!completed) dest.delete()
        }
    }

    private fun tryRescaleAndReencode(
        resolver: ContentResolver,
        uri: Uri,
        mime: String?,
        cacheRoot: File,
        canonicalRoot: String,
    ): File? {
        val (origW, origH) = probeBounds(resolver, uri) ?: return null
        if (mime in KEEP_AS_IS_MIMES && max(origW, origH) <= MAX_SIDE) {
            return null
        }
        val bitmap = decodeScaledBitmap(resolver, uri, origW, origH) ?: return null
        return try {
            val usePng = bitmap.hasAlpha() || mime == "image/png"
            val ext = if (usePng) "png" else "jpg"
            val dest = safeTargetFile(cacheRoot, canonicalRoot, ext)
            var ok = false
            try {
                dest.outputStream().use { out ->
                    val format = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                    if (!bitmap.compress(format, JPEG_QUALITY, out)) return null
                }
                ok = true
                dest
            } finally {
                if (!ok) dest.delete()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun probeBounds(resolver: ContentResolver, uri: Uri): Pair<Int, Int>? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        val w = opts.outWidth
        val h = opts.outHeight
        if (w > 0 && h > 0) w to h else null
    }.getOrNull()

    private fun decodeScaledBitmap(resolver: ContentResolver, uri: Uri, origW: Int, origH: Int): Bitmap? = runCatching {
        val (targetW, targetH) = fitDimensions(origW, origH)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(targetW, targetH)
            }
        } else {
            var sample = 1
            while ((origW / (sample * 2)) >= targetW && (origH / (sample * 2)) >= targetH) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }.getOrNull()

    private fun safeTargetFile(cacheRoot: File, canonicalRoot: String, ext: String): File {
        val name = "share-${UUID.randomUUID().toString().replace("-", "").take(12)}.$ext"
        val candidate = File(cacheRoot, name)
        check(candidate.canonicalPath.startsWith(canonicalRoot)) { "非法缓存目标路径" }
        return candidate
    }

    private fun copyBounded(input: InputStream, dest: File, maxBytes: Long) {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        dest.outputStream().use { out ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                check(total <= maxBytes) { "分享图片体积超出上限（${maxBytes / (1024 * 1024)} MiB）" }
                out.write(buf, 0, read)
            }
        }
    }

    private fun extensionForMime(mime: String?): String = when (mime) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "jpg"
    }

    private fun pruneStaleFiles(cacheRoot: File, nowMs: Long) {
        cacheRoot.listFiles()?.forEach { file ->
            if (file.isFile && nowMs - file.lastModified() > STALE_AGE_MS) {
                file.delete()
            }
        }
    }
}
