package top.wkbin.taixu.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.miuix.LocalGlassSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.glass.GlassCard

@Composable
fun RuntimeSheetCard(
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalGlassSheet.current && containerColor == null) {
        if (onClick != null) {
            GlassCard(
                onClick = onClick,
                modifier = modifier,
                cornerRadius = CardDefaults.CornerRadius,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(Modifier.padding(contentPadding), content = content)
            }
        } else {
            GlassCard(
                modifier = modifier,
                cornerRadius = CardDefaults.CornerRadius,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(Modifier.padding(contentPadding), content = content)
            }
        }
    } else {
        RuntimeCard(
            modifier = modifier,
            containerColor = containerColor ?: RuntimeTheme.colorScheme.surfaceContainerHigh,
            contentPadding = contentPadding,
            onClick = onClick,
            content = content,
        )
    }
}
