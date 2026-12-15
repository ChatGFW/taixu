package top.wkbin.taixu.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageModelResolutionTest {

    @Test
    fun `file scheme becomes a File so Coil reads from disk`() {
        val model = resolveImageModel("file:///workspace/photo.png")
        assertTrue(model is File)
        assertEquals("/workspace/photo.png", (model as File).invariantSeparatorsPath)
    }

    @Test
    fun `absolute path becomes a File`() {
        val model = resolveImageModel("/sdcard/Download/a.jpg")
        assertTrue(model is File)
        assertEquals("/sdcard/Download/a.jpg", (model as File).invariantSeparatorsPath)
    }

    @Test
    fun `network data and content sources stay raw strings`() {
        listOf(
            "https://example.com/a.png",
            "data:image/png;base64,aGVsbG8=",
            "content://media/external/images/1",
        ).forEach { source ->
            assertEquals(source, resolveImageModel(source))
        }
    }

    @Test
    fun `surrounding whitespace is trimmed before resolving`() {
        assertEquals("https://example.com/a.png", resolveImageModel("  https://example.com/a.png\n"))
        assertTrue(resolveImageModel(" /tmp/x.png ") is File)
    }
}
