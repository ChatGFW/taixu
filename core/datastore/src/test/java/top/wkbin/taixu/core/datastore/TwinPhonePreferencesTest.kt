package top.wkbin.taixu.core.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TwinPhonePreferencesTest {
    @Test
    fun `defaults to TASK_ONLY and persists ALWAYS and OFF modes`() = runBlocking {
        val tempDir = Files.createTempDirectory("twin-pip-prefs-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(tempDir, "twin.preferences_pb") },
            )
            val prefs = TwinPhonePreferences(dataStore)
            assertEquals(TwinPhonePipMode.TASK_ONLY, prefs.pipMode.first())
            assertEquals(false, prefs.isVirtualDisplayEnabled())

            prefs.setPipMode(TwinPhonePipMode.ALWAYS)
            assertEquals(TwinPhonePipMode.ALWAYS, prefs.pipMode.first())

            prefs.setPipMode(TwinPhonePipMode.OFF)
            assertEquals(TwinPhonePipMode.OFF, prefs.pipMode.first())

            prefs.setVirtualDisplayEnabled(true)
            assertEquals(true, prefs.isVirtualDisplayEnabled())
            prefs.setVirtualDisplayEnabled(false)
            assertEquals(false, prefs.isVirtualDisplayEnabled())
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
