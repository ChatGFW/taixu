package top.wkbin.taixu.ui.chat

import android.net.Uri
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatAttachmentPreviewModelTest {

    private val uri = Uri.parse("content://media/external/images/42")

    @Test
    fun `host copy wins so the preview survives permission expiry`() {
        val attachment = ChatAttachment(
            name = "photo.png",
            isImage = true,
            sizeBytes = 2048,
            uri = uri,
            hostFilePath = "/data/files/attachments/photo.png",
        )

        val model = attachment.previewModel()

        assertTrue(model is File)
        assertEquals("/data/files/attachments/photo.png", (model as File).invariantSeparatorsPath)
    }

    @Test
    fun `falls back to the picked uri when no host copy exists`() {
        val attachment = ChatAttachment(name = "photo.png", isImage = true, sizeBytes = 8, uri = uri)

        assertEquals(uri, attachment.previewModel())
    }

    @Test
    fun `blank host path still falls back to the uri`() {
        val attachment = ChatAttachment(
            name = "photo.png",
            isImage = true,
            sizeBytes = 8,
            uri = uri,
            hostFilePath = "  ",
        )

        assertEquals(uri, attachment.previewModel())
    }

    @Test
    fun `documents have no image preview model`() {
        val attachment = ChatAttachment(
            name = "report.docx",
            isImage = false,
            sizeBytes = 4096,
            uri = uri,
            hostFilePath = "/data/files/attachments/report.docx",
        )

        assertNull(attachment.previewModel())
    }

    @Test
    fun `image without any readable source has no preview model`() {
        val attachment = ChatAttachment(name = "photo.png", isImage = true, sizeBytes = 8, uri = Uri.EMPTY)

        assertNull(attachment.previewModel())
    }
}
