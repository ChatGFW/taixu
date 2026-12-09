package top.wkbin.taixu.navigation

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ShareImagePreparerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `fitDimensions and isScalableMime enforce limits cleanly`() {
        assertEquals(1080 to 1920, ShareImagePreparer.fitDimensions(1080, 1920))
        val (w, h) = ShareImagePreparer.fitDimensions(5120, 2560)
        assertEquals(2560, w)
        assertEquals(1280, h)

        assertTrue(ShareImagePreparer.isScalableMime("image/png"))
        assertTrue(ShareImagePreparer.isScalableMime("image/heic"))
        assertFalse(ShareImagePreparer.isScalableMime("image/gif"))
        assertFalse(ShareImagePreparer.isScalableMime("image/svg+xml"))
        assertFalse(ShareImagePreparer.isScalableMime("text/plain"))
    }

    @Test
    fun `extractSharedImages supports single multi and rejects non-image`() {
        val uri1 = Uri.parse("content://media/external/images/media/1")
        val uri2 = Uri.parse("content://media/external/images/media/2")

        val single = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri1)
            putExtra(Intent.EXTRA_TEXT, "帮我看看这张截图")
        }
        val singlePayload = ShareIntentExtractor.extractSharedImages(single)
        assertNotNull(singlePayload)
        assertEquals(listOf(uri1), singlePayload!!.uris)
        assertEquals("帮我看看这张截图", singlePayload.caption)

        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2))
            clipData = ClipData.newRawUri("img", uri1)
        }
        val multiPayload = ShareIntentExtractor.extractSharedImages(multi)
        assertNotNull(multiPayload)
        assertEquals(listOf(uri1, uri2), multiPayload!!.uris)

        val plainText = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "hi")
        }
        assertNull(ShareIntentExtractor.extractSharedImages(plainText))
        assertEquals("hi", ShareIntentExtractor.extractSharedText(plainText))
    }

    @Test
    fun `stageSharedImages copies valid bytes into isolated cache directory`() {
        val src = tempFolder.newFile("shot.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64) { 3 })
        }
        val ctx = RuntimeEnvironment.getApplication()
        val staged = ShareImagePreparer.stageSharedImages(ctx, listOf(Uri.fromFile(src)))
        assertEquals(1, staged.size)
        val outFile = staged.single()
        assertTrue(outFile.isFile)
        assertTrue(outFile.canonicalPath.startsWith(File(ctx.cacheDir, "shared_images").canonicalPath))
    }
}
