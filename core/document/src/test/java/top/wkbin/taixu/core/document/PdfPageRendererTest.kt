package top.wkbin.taixu.core.document

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfPageRendererTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `pdfPageBitmapSize clamps width bounds and prevents tall page height overflow`() {
        // Normal A4 aspect: width clamped to requested
        assertEquals(1080 to 1528, pdfPageBitmapSize(pageWidth = 595, pageHeight = 842, requestedWidth = 1080))
        // Minimum clamp to 64px
        assertEquals(64 to 90, pdfPageBitmapSize(pageWidth = 595, pageHeight = 842, requestedWidth = 10))
        // Maximum clamp to 2400px
        assertEquals(2400 to 2400, pdfPageBitmapSize(pageWidth = 500, pageHeight = 500, requestedWidth = 4000))
        // Ultra-tall receipt page: height clamped to 4800px and width scaled down proportionally
        val (w, h) = pdfPageBitmapSize(pageWidth = 200, pageHeight = 4000, requestedWidth = 1200)
        assertEquals(4800, h)
        assertEquals(240, w)
    }

    @Test
    fun `renderer reports failure cleanly on missing or malformed PDF files`(): Unit = runBlocking {
        val missing = File(tempFolder.root, "missing.pdf")
        val corrupt = tempFolder.newFile("bad.pdf").apply { writeText("not a pdf") }
        PdfPageRenderer().use { renderer ->
            assertTrue(renderer.inspect(missing).isFailure)
            assertTrue(renderer.renderPagePng(corrupt, 0).isFailure)
        }
    }
}
