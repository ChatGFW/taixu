package top.wkbin.taixu.ui.settings

import android.app.AppOpsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RestrictedSettingsHelperTest {
    @Test
    fun `below Android 13 is always clear regardless of mode`() {
        assertEquals(
            RestrictedSettingsState.CLEAR,
            RestrictedSettingsHelper.evaluateState(32, AppOpsManager.MODE_ERRORED, null),
        )
    }

    @Test
    fun `maps AppOps modes and Android 15 sideload sources accurately`() {
        assertEquals(
            RestrictedSettingsState.CLEAR,
            RestrictedSettingsHelper.evaluateState(34, AppOpsManager.MODE_ALLOWED, null),
        )
        assertEquals(
            RestrictedSettingsState.GUARDED,
            RestrictedSettingsHelper.evaluateState(34, AppOpsManager.MODE_ERRORED, null),
        )
        assertEquals(
            RestrictedSettingsState.ACKNOWLEDGED,
            RestrictedSettingsHelper.evaluateState(34, AppOpsManager.MODE_IGNORED, null),
        )
        assertEquals(
            RestrictedSettingsState.GUARDED,
            RestrictedSettingsHelper.evaluateState(
                35,
                AppOpsManager.MODE_DEFAULT,
                RestrictedSettingsHelper.PACKAGE_SOURCE_DOWNLOADED_FILE,
            ),
        )
        assertEquals(
            RestrictedSettingsState.CLEAR,
            RestrictedSettingsHelper.evaluateState(
                35,
                AppOpsManager.MODE_DEFAULT,
                RestrictedSettingsHelper.PACKAGE_SOURCE_STORE,
            ),
        )
        assertEquals(
            RestrictedSettingsState.UNKNOWN,
            RestrictedSettingsHelper.evaluateState(35, AppOpsManager.MODE_DEFAULT, null),
        )
    }

    @Test
    fun `provides guidance text only for guarded and acknowledged states`() {
        assertNull(RestrictedSettingsHelper.guidanceSummary(RestrictedSettingsState.CLEAR))
        assertNull(RestrictedSettingsHelper.guidanceSummary(RestrictedSettingsState.UNKNOWN))
        assertNotNull(RestrictedSettingsHelper.guidanceSummary(RestrictedSettingsState.GUARDED))
        assertNotNull(RestrictedSettingsHelper.guidanceSummary(RestrictedSettingsState.ACKNOWLEDGED))
    }
}
