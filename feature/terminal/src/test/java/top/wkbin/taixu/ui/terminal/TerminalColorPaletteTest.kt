package top.wkbin.taixu.ui.terminal

import com.termux.terminal.TerminalColors
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalColorPaletteTest {

    @Test
    fun `applyTerminalColorScheme updates Termux default palette for every preset`() {
        val cases = listOf(
            "obsidian" to Triple(0xFF0F1117.toInt(), 0xFFE2E2E9.toInt(), 0xFF60A5FA.toInt()),
            "matrix" to Triple(0xFF0A0F0D.toInt(), 0xFF10B981.toInt(), 0xFF34D399.toInt()),
            "amber" to Triple(0xFF140F0A.toInt(), 0xFFF59E0B.toInt(), 0xFFFBBF24.toInt()),
            "aurora" to Triple(0xFF0D1424.toInt(), 0xFF38BDF8.toInt(), 0xFF818CF8.toInt()),
            "unknown" to Triple(0xFF0F1117.toInt(), 0xFFE2E2E9.toInt(), 0xFF60A5FA.toInt()),
        )

        for ((scheme, expected) in cases) {
            applyTerminalColorScheme(scheme, emptyList())
            val defaults = TerminalColors.COLOR_SCHEME.mDefaultColors
            assertEquals("background for $scheme", expected.first, defaults[TextStyle.COLOR_INDEX_BACKGROUND])
            assertEquals("foreground for $scheme", expected.second, defaults[TextStyle.COLOR_INDEX_FOREGROUND])
            assertEquals("cursor for $scheme", expected.third, defaults[TextStyle.COLOR_INDEX_CURSOR])
        }
    }
}
