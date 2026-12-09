package top.wkbin.taixu.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleBackground

/** Shared destination tile: aligns 32dp squircle icon badge and label baseline with WorkbenchActionTile. */
@Composable
fun RuntimeNavigationTile(title: String, icon: RuntimeIconName, onClick: () -> Unit,
    modifier: Modifier = Modifier, active: Boolean = false, showChevron: Boolean = false) {
    val colors = RuntimeTheme.colorScheme
    val tint = if (active) colors.onSecondaryContainer else colors.onSurface
    val iconContainer = if (active) colors.onSecondaryContainer.copy(alpha = 0.12f) else colors.surfaceContainerHigh
    val iconTint = if (active) colors.onSecondaryContainer else colors.onSurface.copy(alpha = 0.85f)
    RuntimeSheetCard(
        modifier = modifier.heightIn(min = 48.dp).semantics { selected = active },
        onClick = onClick,
        containerColor = if (active) colors.secondaryContainer else null,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(32.dp).squircleBackground(iconContainer, 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                RuntimeIcon(icon, Modifier.size(18.dp), iconTint)
            }
            Text(
                title,
                Modifier.weight(1f),
                style = RuntimeTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showChevron) RuntimeIcon(RuntimeIconName.ChevronRight, Modifier.size(16.dp), iconTint)
        }
    }
}
