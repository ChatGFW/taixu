package top.wkbin.taixu.core.common.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFilePolicyTest {

    @Test
    fun `acceptTypes normalizes comma lists expands extensions and collapses wildcard`() {
        val extMap = mapOf(
            "png" to "image/png",
            "pdf" to "application/pdf",
            "bad" to "not-a-mime",
        )

        assertEquals(
            listOf("image/png", "application/pdf"),
            WebFilePolicy.acceptTypes(listOf(" .PNG , image/png ", ".pdf", ".bad", "garbage/"), extMap::get),
        )
        assertEquals(listOf("*/*"), WebFilePolicy.acceptTypes(listOf("image/*", "*/*"), extMap::get))
        assertEquals(listOf("*/*"), WebFilePolicy.acceptTypes(listOf("", "invalid"), extMap::get))
    }

    @Test
    fun `isExternalContentUri allows own authority and blocks third party providers`() {
        val appId = "top.wkbin.taixu"
        assertFalse(WebFilePolicy.isExternalContentUri("content://$appId/files/a.txt", appId))
        assertFalse(WebFilePolicy.isExternalContentUri("content://$appId.fileprovider/shared/a.txt", appId))
        assertFalse(WebFilePolicy.isExternalContentUri("file:///sdcard/a.txt", appId))

        assertTrue(WebFilePolicy.isExternalContentUri("content://com.android.providers.media.documents/document/1", appId))
        assertTrue(WebFilePolicy.isExternalContentUri("content://com.thirdparty.other/item", appId))
    }
}
