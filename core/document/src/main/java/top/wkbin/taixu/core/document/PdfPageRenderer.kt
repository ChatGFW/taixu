package top.wkbin.taixu.core.document

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * 在双维度上限内计算 PDF 渲染目标分辨率，防止超长竖版页面触发大位图 OOM
 * （净室移植自 dsh-Go `pdfPageBitmapSize`）。
 */
fun pdfPageBitmapSize(pageWidth: Int, pageHeight: Int, requestedWidth: Int): Pair<Int, Int> {
    val safePageW = pageWidth.coerceAtLeast(1)
    val safePageH = pageHeight.coerceAtLeast(1)
    val width = requestedWidth.coerceIn(64, 2400)
    val height = width.toLong() * safePageH / safePageW
    if (height <= 4800L) {
        return width to height.toInt().coerceAtLeast(1)
    }
    val clampedWidth = (4800L * safePageW / safePageH).toInt().coerceAtLeast(1)
    return clampedWidth to 4800
}

data class PdfPageSize(
    val index: Int,
    val width: Int,
    val height: Int,
)

/**
 * 受限尺寸 PDF 页面 PNG 渲染器（兼容 Android 10–17，单线程串行访问非线程安全的 [PdfRenderer]）。
 * 用于扫描件 PDF 或 Android < 15 无法直接抽取矢量文字时的视觉理解降级。
 */
class PdfPageRenderer : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "taixu-pdf-render").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var openPath: String? = null
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    suspend fun inspect(file: File): Result<List<PdfPageSize>> = withContext(dispatcher) {
        runCatching {
            val doc = ensureOpen(file)
            (0 until doc.pageCount).map { idx ->
                doc.openPage(idx).use { page ->
                    PdfPageSize(index = idx, width = page.width, height = page.height)
                }
            }
        }
    }

    suspend fun renderPagePng(
        file: File,
        pageIndex: Int,
        requestedWidth: Int = 1080,
    ): Result<ByteArray> = withContext(dispatcher) {
        runCatching {
            val doc = ensureOpen(file)
            require(pageIndex in 0 until doc.pageCount) { "PDF 页码越界：$pageIndex / ${doc.pageCount}" }
            doc.openPage(pageIndex).use { page ->
                val (w, h) = pdfPageBitmapSize(page.width, page.height, requestedWidth)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    ByteArrayOutputStream().use { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 编码失败" }
                        out.toByteArray()
                    }
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
        }
    }

    suspend fun renderPreviewPages(
        file: File,
        outputDir: File,
        maxPages: Int = 4,
        requestedWidth: Int = 1080,
    ): Result<List<File>> = withContext(dispatcher) {
        runCatching {
            val doc = ensureOpen(file)
            val limit = doc.pageCount.coerceAtMost(maxPages.coerceIn(1, 12))
            check(outputDir.exists() || outputDir.mkdirs()) { "无法创建预览输出目录" }
            val prefix = file.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "pdf" }
            val files = ArrayList<File>(limit)
            for (idx in 0 until limit) {
                val target = File(outputDir, "${prefix}_p${idx + 1}.png")
                doc.openPage(idx).use { page ->
                    val (w, h) = pdfPageBitmapSize(page.width, page.height, requestedWidth)
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        target.outputStream().use { out ->
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 编码失败" }
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }
                files += target
            }
            files
        }
    }

    override fun close() {
        runCatching {
            renderer?.close()
            pfd?.close()
        }
        renderer = null
        pfd = null
        openPath = null
        dispatcher.close()
    }

    private fun ensureOpen(file: File): PdfRenderer {
        val canonical = file.absolutePath
        renderer?.let { existing ->
            if (openPath == canonical) return existing
        }
        closeDocOnly()
        require(file.isFile && file.length() > 0L) { "PDF 文件不存在或为空" }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            val created = PdfRenderer(descriptor)
            pfd = descriptor
            renderer = created
            openPath = canonical
            created
        } catch (t: Throwable) {
            runCatching { descriptor.close() }
            throw t
        }
    }

    private fun closeDocOnly() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        renderer = null
        pfd = null
        openPath = null
    }
}
