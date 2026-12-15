package top.wkbin.taixu.harness.groupchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AttachmentPromptTextTest {
    @Test
    fun `parses mount block at tail and splits image and document names`() {
        val raw = """
            帮我看下这两个文件
            第二行正文

            ${AttachmentPromptText.MOUNT_HEADER}
            - photo.png：/attachments/s1/0-photo.png
            - 需求.pdf：/attachments/s1/1-需求.pdf
        """.trimIndent()

        val parsed = AttachmentPromptText.parseMountBlock(raw)

        assertEquals("帮我看下这两个文件\n第二行正文", parsed?.userText)
        assertEquals(listOf("photo.png", "需求.pdf"), parsed?.fileNames)
        assertEquals(listOf("photo.png"), parsed?.imageFileNames)
        assertEquals(listOf("需求.pdf"), parsed?.documentFileNames)
    }

    @Test
    fun `keeps text unchanged when header is hand written inside the body`() {
        val raw = "为什么会出现 ${AttachmentPromptText.MOUNT_HEADER} 这一行？\n\n补充说明"

        assertNull(AttachmentPromptText.parseMountBlock(raw))
    }

    @Test
    fun `rejects block whose rows are not attachment rows`() {
        val raw = """
            正文

            ${AttachmentPromptText.MOUNT_HEADER}
            - photo.png：/attachments/s1/0-photo.png
            这一行不是清单行
        """.trimIndent()

        assertNull(AttachmentPromptText.parseMountBlock(raw))
    }

    @Test
    fun `rejects block that is not at the message tail`() {
        val raw = """
            正文

            ${AttachmentPromptText.MOUNT_HEADER}
            - photo.png：/attachments/s1/0-photo.png

            后面还有用户自己写的话
        """.trimIndent()

        assertNull(AttachmentPromptText.parseMountBlock(raw))
    }

    @Test
    fun `returns null when there is no mount block`() {
        assertNull(AttachmentPromptText.parseMountBlock("普通消息，没有附件"))
    }
}
