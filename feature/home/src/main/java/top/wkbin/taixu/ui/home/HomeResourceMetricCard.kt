package top.wkbin.taixu.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.*

@Composable
internal fun ResourceMetricCard(
    modifier: Modifier = Modifier,
    title: String,
    primaryValue: String,
    secondaryValue: String,
    progress: Float,
    progressText: String,
    extraInfo: String,
    accentColor: Color,
    icon: RuntimeIconName,
    onClick: (() -> Unit)? = null,
) {
    val effectiveAccent = when {
        progress >= 0.9f -> RuntimeTheme.colorScheme.error
        progress >= 0.8f -> RuntimeTheme.colorScheme.tertiary
        else -> accentColor
    }
    RuntimeCard(
        modifier = modifier,
        containerColor = RuntimeTheme.colorScheme.surfaceContainer,
        shape = RuntimeTheme.shapes.extraLarge,
        contentPadding = PaddingValues(16.dp),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = RuntimeTheme.typography.labelMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .squircleBackground(effectiveAccent.copy(alpha = 0.12f), 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RuntimeIcon(
                        name = icon,
                        modifier = Modifier.size(15.dp),
                        tint = effectiveAccent,
                    )
                }
            }

            Text(
                text = primaryValue,
                style = RuntimeTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = RuntimeTheme.colorScheme.onSurface,
            )

            RuntimeLinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = effectiveAccent,
                trackColor = RuntimeTheme.colorScheme.surfaceContainerHighest,
                wavy = false,
            )

            Text(
                text = "$progressText · $secondaryValue",
                style = RuntimeTheme.typography.bodySmall,
                color = if (progress >= 0.8f) effectiveAccent else RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = extraInfo,
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

