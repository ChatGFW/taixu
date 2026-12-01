package top.wkbin.taixu.ui.terminal

import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import java.util.Properties

internal data class TerminalPaletteColors(
    val backgroundHex: String,
    val foregroundHex: String,
    val cursorHex: String,
)

internal fun terminalPaletteFor(scheme: String): TerminalPaletteColors = when (scheme) {
    "matrix" -> TerminalPaletteColors("#0A0F0D", "#10B981", "#34D399")
    "amber" -> TerminalPaletteColors("#140F0A", "#F59E0B", "#FBBF24")
    "aurora" -> TerminalPaletteColors("#0D1424", "#38BDF8", "#818CF8")
    else -> TerminalPaletteColors("#0F1117", "#E2E2E9", "#60A5FA")
}

internal fun terminalColorProperties(scheme: String): Properties = Properties().apply {
    val palette = terminalPaletteFor(scheme)
    setProperty("background", palette.backgroundHex)
    setProperty("foreground", palette.foregroundHex)
    setProperty("cursor", palette.cursorHex)
}

/**
 * 将外观设置中的终端配色方案同步到 Termux 全局默认调色板，并刷新已有会话的当前调色板。
 * 必须在 [com.termux.view.TerminalView.attachSession] 之前调用，确保新建 Emulator 立即生效。
 */
internal fun applyTerminalColorScheme(
    scheme: String,
    sessions: Collection<TerminalSession>,
) {
    TerminalColors.COLOR_SCHEME.updateWith(terminalColorProperties(scheme))
    for (session in sessions) {
        val emulator = session.emulator ?: continue
        emulator.mColors.reset()
        session.onColorsChanged()
    }
}
