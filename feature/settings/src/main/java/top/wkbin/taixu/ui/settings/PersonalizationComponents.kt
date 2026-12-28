package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import top.wkbin.taixu.ui.miuix.*
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.wkbin.taixu.ui.miuix.runtimeCardColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.*
import top.wkbin.taixu.ui.settings.LocalizedText as Text

@Composable
internal fun PersonalizationScaffold(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) =
    RuntimeSettingsScaffold(title, onBack, itemSpacing = SettingsDensity.sectionGap, content = content)

@Composable
internal fun PersonalizationSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        RuntimeSectionTitle(resolveLegacyString(title))
        content()
    }
}

/** Consecutive segments join into one miuix card: only the group's outer corners are rounded. */
@Composable
internal fun PreferenceSurface(
    first: Boolean = true,
    last: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val radius = MiuixCardDefaults.CornerRadius
    val top = if (first) radius else 0.dp
    val bottom = if (last) radius else 0.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(runtimeCardColor(), top, top, bottom, bottom)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        content()
        if (!last) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                thickness = 0.5.dp,
                color = RuntimeTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            )
        }
    }
}

internal class PreferenceGroupScope {
    val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

@Composable
internal fun PreferenceSegments(block: PreferenceGroupScope.() -> Unit) {
    val rows = PreferenceGroupScope().apply(block).rows
    Column {
        rows.forEachIndexed { index, segment ->
            PreferenceSurface(first = index == 0, last = index == rows.lastIndex) { segment() }
        }
    }
}

@Composable
internal fun PersonalizationToggle(
    icon: RuntimeIconName,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    RuntimeSwitchPreference(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = resolveLegacyString(title),
        summary = resolveLegacyString(subtitle),
        startAction = { SettingsRowIcon(icon) },
        enabled = enabled,
    )
}

@Composable
internal fun PreferenceText(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(SettingsDensity.textGap)) {
        Text(title, style = settingsTitleStyle(), color = RuntimeTheme.colorScheme.onSurface)
        Text(subtitle, style = settingsSupportingStyle(), color = RuntimeTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ThemeOptionRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    RuntimeRadioPreference(
        selected = selected,
        onClick = onClick,
        title = resolveLegacyString(title),
        summary = resolveLegacyString(subtitle),
    )
}

@Composable
internal fun PreferenceSlider(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    var lastNotifiedLabel by remember { mutableStateOf(valueLabel) }
    RuntimeSliderPreference(
        value = value,
        onValueChange = { next ->
            onValueChange(next)
            if (valueLabel != lastNotifiedLabel) {
                lastNotifiedLabel = valueLabel
                TaiXuHaptics.detent(context)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = title },
        title = resolveLegacyString(title),
        valueText = valueLabel,
        valueRange = range,
        steps = steps,
        onValueChangeFinished = onFinished,
    )
}
