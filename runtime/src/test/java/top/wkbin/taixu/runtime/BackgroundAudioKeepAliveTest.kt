package top.wkbin.taixu.runtime

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundAudioKeepAliveTest {

    @After
    fun tearDown() {
        BackgroundAudioKeepAlive.resetDefaultBackendForTest()
    }

    @Test
    fun `policy plays only when enabled leased and backgrounded`() {
        assertFalse(BackgroundAudioPolicy.shouldPlay(enabled = false, hasActiveLease = true, appInForeground = false))
        assertFalse(BackgroundAudioPolicy.shouldPlay(enabled = true, hasActiveLease = false, appInForeground = false))
        assertFalse(BackgroundAudioPolicy.shouldPlay(enabled = true, hasActiveLease = true, appInForeground = true))
        assertTrue(BackgroundAudioPolicy.shouldPlay(enabled = true, hasActiveLease = true, appInForeground = false))
    }

    @Test
    fun `controller starts audio when backgrounded during active lease and stops immediately on foreground or release`() {
        var starts = 0
        var stops = 0
        val fakeBackend = object : SilentAudioBackend {
            override var isPlaying: Boolean = false
            override fun start(): Boolean {
                starts++
                isPlaying = true
                return true
            }
            override fun stop() {
                stops++
                isPlaying = false
            }
        }
        val ctx = RuntimeEnvironment.getApplication()
        BackgroundAudioKeepAlive.installBackendForTest(fakeBackend)

        // Enable while idle + foreground -> silent audio stays off
        BackgroundAudioKeepAlive.setEnabled(ctx, true)
        assertFalse(BackgroundAudioKeepAlive.status.value.active)
        assertEquals(0, starts)

        // Lease acquired while still in foreground -> still off
        BackgroundAudioKeepAlive.onLeaseStateChanged(true)
        assertFalse(BackgroundAudioKeepAlive.status.value.active)

        // App moves to background while lease active -> starts
        BackgroundAudioKeepAlive.onForegroundChanged(false)
        assertTrue(BackgroundAudioKeepAlive.status.value.active)
        assertEquals(1, starts)

        // Returning to foreground immediately stops track
        BackgroundAudioKeepAlive.onForegroundChanged(true)
        assertFalse(BackgroundAudioKeepAlive.status.value.active)
        assertEquals(1, stops)

        // Background again then release lease -> stops
        BackgroundAudioKeepAlive.onForegroundChanged(false)
        assertTrue(BackgroundAudioKeepAlive.status.value.active)
        BackgroundAudioKeepAlive.onLeaseStateChanged(false)
        assertFalse(BackgroundAudioKeepAlive.status.value.active)
        assertEquals(2, stops)
    }
}
