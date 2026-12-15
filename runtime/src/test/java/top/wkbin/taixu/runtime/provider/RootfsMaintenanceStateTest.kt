package top.wkbin.taixu.runtime.provider

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootfsMaintenanceStateTest {

    @Test
    fun `persists active maintenance distro rejects unsafe ids and clears cleanly`() {
        val appFilesDir = Files.createTempDirectory("taixu-maint-test").toFile()
        try {
            assertNull(RootfsMaintenanceState.activeDistroId(appFilesDir))
            assertFalse(RootfsMaintenanceState.isActive(appFilesDir))

            val entered = RootfsMaintenanceState.enter(appFilesDir, "  Ubuntu ")
            assertEquals("ubuntu", entered)
            assertTrue(RootfsMaintenanceState.isActive(appFilesDir))
            assertEquals("ubuntu", RootfsMaintenanceState.activeDistroId(appFilesDir))

            var rejected = false
            try {
                RootfsMaintenanceState.enter(appFilesDir, "../escape")
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected unsafe distroId rejection", rejected)

            RootfsMaintenanceState.exit(appFilesDir)
            assertNull(RootfsMaintenanceState.activeDistroId(appFilesDir))
            assertFalse(RootfsMaintenanceState.isActive(appFilesDir))
        } finally {
            RootfsMaintenanceState.exit(appFilesDir)
            appFilesDir.deleteRecursively()
        }
    }
}
