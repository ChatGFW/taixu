package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessibilityNodeTreeUnicodeTest {
    private val rocket = "\uD83D\uDE80"

    private fun hasLoneSurrogate(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c.isHighSurrogate() && (i + 1 >= text.length || !text[i + 1].isLowSurrogate())) return true
            if (c.isLowSurrogate() && (i - 1 < 0 || !text[i - 1].isHighSurrogate())) return true
        }
        return false
    }

    @Test
    fun `formatIndexedForPhoneAgent avoids lone surrogates on activity, text, and desc caps`() {
        val observation = ScreenObservation(
            packageName = "com.example.app",
            activityName = "a".repeat(39) + rocket + "Activity",
            nodes = listOf(
                GuiNode(
                    id = 1,
                    text = "t".repeat(47) + rocket + "tail",
                    contentDesc = "d".repeat(47) + rocket + "desc",
                    resourceId = "com.example.app:id/btn",
                    className = "android.widget.Button",
                    packageName = "com.example.app",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(0, 0, 100, 100),
                ),
            ),
        )

        val formatted = AccessibilityNodeTreeReader.formatIndexedForPhoneAgent(observation, 1080, 2400)
        assertTrue(formatted.contains("com.example.app"))
        assertFalse("Lone surrogate in UI tree summary: $formatted", hasLoneSurrogate(formatted))
    }
}
