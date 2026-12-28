package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Immutable
internal data class DiffPalette(
    val outerBg: Color,
    val codeBg: Color,
    val codeFg: Color,
    val codeMutedFg: Color,
    val addedBg: Color,
    val addedFg: Color,
    val removedBg: Color,
    val removedFg: Color,
    val headerBg: Color,
    val headerFg: Color,
    val hunkBg: Color,
    val hunkFg: Color,
    val chipBg: Color,
    val chipFg: Color,
    val editorChipBg: Color,
    val editorChipFg: Color,
)

@Composable
internal fun rememberDiffPalette(): DiffPalette {
    val isDark = RuntimeTheme.colorScheme.surface.luminance() < 0.5f
    val primary = RuntimeTheme.colorScheme.primary
    return remember(isDark, primary) {
        if (isDark) {
            DiffPalette(
                outerBg = Color(0xFF131720),
                codeBg = Color(0xFF0D1117),
                codeFg = Color(0xFFDCE6F5),
                codeMutedFg = Color(0xFF9AA7B8),
                addedBg = Color(0xFF0E2E1E),
                addedFg = Color(0xFF7EE787),
                removedBg = Color(0xFF38141B),
                removedFg = Color(0xFFFFA198),
                headerBg = Color(0xFF1A2230),
                headerFg = Color(0xFF9FB3C8),
                hunkBg = Color(0xFF162436),
                hunkFg = Color(0xFF82AAFF),
                chipBg = primary.copy(alpha = 0.16f),
                chipFg = Color(0xFF8CC4FF),
                editorChipBg = Color(0xFF163024),
                editorChipFg = Color(0xFF7EE787),
            )
        } else {
            DiffPalette(
                outerBg = Color(0xFFF3F5F8),
                codeBg = Color(0xFFFFFFFF),
                codeFg = Color(0xFF1F2328),
                codeMutedFg = Color(0xFF57606A),
                addedBg = Color(0xFFE6FFEC),
                addedFg = Color(0xFF116329),
                removedBg = Color(0xFFFFEBE9),
                removedFg = Color(0xFFCF222E),
                headerBg = Color(0xFFEAEEF2),
                headerFg = Color(0xFF57606A),
                hunkBg = Color(0xFFDDF4FF),
                hunkFg = Color(0xFF0969DA),
                chipBg = primary.copy(alpha = 0.10f),
                chipFg = primary,
                editorChipBg = Color(0xFFDCFCE7),
                editorChipFg = Color(0xFF15803D),
            )
        }
    }
}

@Composable
internal fun DiffActionChip(icon: RuntimeIconName, label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier.squircleSurface(bg, 6.dp).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RuntimeIcon(icon, Modifier.size(12.dp), tint = fg)
        Text(text = label, style = RuntimeTheme.typography.labelSmall, color = fg)
    }
}
