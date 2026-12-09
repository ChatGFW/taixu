package top.wkbin.taixu.ui.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceImportProgressTest {

    @Test
    fun `workspaceImportProgress parses latest carriage-return line and percentage`() {
        val progress = workspaceImportProgress("remote: Counting objects: 100%\rReceiving objects:  42% (21/50)")

        assertEquals("Receiving objects:  42% (21/50)", progress?.text)
        assertEquals(42, progress?.percent)
    }

    @Test
    fun `workspaceImportProgress returns null for blank chunk`() {
        assertNull(workspaceImportProgress("  \r\n "))
    }

    @Test
    fun `formatArchiveSize formats bytes across units`() {
        assertEquals("512 B", formatArchiveSize(512))
        assertEquals("2.0 KB", formatArchiveSize(2048))
        assertEquals("1.5 MB", formatArchiveSize(1536L * 1024L))
        assertEquals("2.00 GB", formatArchiveSize(2L * 1024L * 1024L * 1024L))
    }
}
