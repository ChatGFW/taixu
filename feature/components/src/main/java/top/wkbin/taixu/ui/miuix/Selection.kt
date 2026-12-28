package top.wkbin.taixu.ui.miuix

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.LocalContentColor

data class ChipColors(val containerColor: Color, val labelColor: Color,
    val selectedContainerColor: Color, val selectedLabelColor: Color)

object FilterChipDefaults {
    @Composable
    fun filterChipColors(
        containerColor: Color = RuntimeTheme.colorScheme.surfaceContainerHigh,
        labelColor: Color = RuntimeTheme.colorScheme.onSurface,
        selectedContainerColor: Color = RuntimeTheme.colorScheme.tertiaryContainer,
        selectedLabelColor: Color = RuntimeTheme.colorScheme.onTertiaryContainer,
        selectedLeadingIconColor: Color = selectedLabelColor,
    ) = ChipColors(containerColor, labelColor, selectedContainerColor, selectedLabelColor)
}

@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: Shape = RuntimeTheme.shapes.small,
    colors: ChipColors = FilterChipDefaults.filterChipColors(),
) {
    val bg = if (selected) colors.selectedContainerColor else colors.containerColor
    val fg = if (selected) colors.selectedLabelColor else colors.labelColor
    val radius = shape.uniformRadius()
    if (radius != null) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            Row(
                modifier = modifier
                    .squircleSurface(bg, radius)
                    .selectable(selected, enabled = enabled, role = Role.Checkbox, onClick = onClick)
                    .heightIn(min = 34.dp)
                    .padding(horizontal = 13.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadingIcon?.invoke()
                label()
                trailingIcon?.invoke()
            }
        }
    } else {
        Surface(
            modifier = modifier.selectable(selected, enabled = enabled, role = Role.Checkbox, onClick = onClick),
            shape = shape,
            color = bg,
            contentColor = fg,
        ) {
            Row(
                Modifier.heightIn(min = 34.dp).padding(horizontal = 13.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadingIcon?.invoke()
                label()
                trailingIcon?.invoke()
            }
        }
    }
}

object SuggestionChipDefaults { val Height = 40.dp }

@Composable
fun SuggestionChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    shape: Shape = RuntimeTheme.shapes.small,
) = FilterChip(false, onClick, label, modifier, enabled, leadingIcon = icon, shape = shape)

@Composable
fun AssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
) = FilterChip(false, onClick, label, modifier, enabled, leadingIcon)

@Composable
fun Badge(
    modifier: Modifier = Modifier,
    containerColor: Color = RuntimeTheme.colorScheme.error,
    contentColor: Color = RuntimeTheme.colorScheme.onError,
    content: (@Composable RowScope.() -> Unit)? = null,
) {
    top.yukonga.miuix.kmp.basic.Badge(modifier, containerColor, contentColor, content)
}

@Composable
fun Tab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    text: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    selectedContentColor: Color = RuntimeTheme.colorScheme.onPrimaryContainer,
    unselectedContentColor: Color = RuntimeTheme.colorScheme.onSurfaceVariant,
) {
    val bg = if (selected) RuntimeTheme.colorScheme.primaryContainer else Color.Transparent
    val fg = if (selected) selectedContentColor else unselectedContentColor
    CompositionLocalProvider(LocalContentColor provides fg) {
        Column(
            modifier = modifier
                .squircleSurface(bg, 12.dp)
                .selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon?.invoke()
            text?.invoke()
        }
    }
}
