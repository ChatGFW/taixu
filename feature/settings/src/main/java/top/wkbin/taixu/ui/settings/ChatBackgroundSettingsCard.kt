package top.wkbin.taixu.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.model.ChatBackgroundStyle
import top.wkbin.taixu.feature.settings.R
import top.wkbin.taixu.ui.components.*

@Composable
internal fun ChatBackgroundSettingsCard(
    viewModel: ChatBackgroundSettingsViewModel? = previewOrNull { koinViewModel() },
) {
    val saved by viewModel?.style?.collectAsStateWithLifecycle() ?: previewStateOf(ChatBackgroundStyle())
    val busy by viewModel?.busy?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    val failed by viewModel?.failed?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    var visibility by remember { mutableFloatStateOf(saved.visibility) }
    var blur by remember { mutableFloatStateOf(saved.blurDp) }
    LaunchedEffect(saved.visibility) { visibility = saved.visibility }
    LaunchedEffect(saved.blurDp) { blur = saved.blurDp }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel?.chooseImage(uri)
    }
    PersonalizationSection(stringResource(R.string.settings_chat_background)) {
    RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.settings_chat_background_description),
                style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.onSurfaceVariant)
            ChatBackgroundPreview(saved.copy(visibility = visibility, blurDp = blur))
            RuntimeActionRow() {
                RuntimeOutlinedButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !busy,
                ) {
                    Text(stringResource(if (busy) R.string.settings_chat_background_loading
                        else R.string.settings_chat_background_choose), maxLines = 1)
                }
                RuntimeOutlinedButton(onClick = { viewModel?.removeImage() },
                    enabled = !busy && saved.imageName != null) {
                    Text(stringResource(R.string.settings_chat_background_remove), maxLines = 1)
                }
            }
            if (failed) Text(stringResource(R.string.settings_chat_background_error),
                style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.error)
            val visibilityLabel = stringResource(R.string.settings_chat_background_visibility, (visibility * 100).roundToInt())
            top.wkbin.taixu.ui.components.RuntimeSliderPreference(
                value = visibility,
                onValueChange = { visibility = it },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = visibilityLabel },
                title = visibilityLabel,
                valueText = "${(visibility * 100).roundToInt()}%",
                valueRange = 0f..1f,
                onValueChangeFinished = { viewModel?.setVisibility(visibility) },
            )
            val blurLabel = stringResource(R.string.settings_chat_background_blur, blur.roundToInt())
            top.wkbin.taixu.ui.components.RuntimeSliderPreference(
                value = blur,
                onValueChange = { blur = it.roundToInt().toFloat() },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = blurLabel },
                title = blurLabel,
                valueText = "${blur.roundToInt()} dp",
                valueRange = 0f..24f,
                steps = 23,
                onValueChangeFinished = { viewModel?.setBlur(blur) },
            )
        }
    }
    }
}

@Composable
private fun ChatBackgroundPreview(style: ChatBackgroundStyle) {
    val label = stringResource(R.string.settings_chat_background_preview)
    Box(Modifier.fillMaxWidth().heightIn(min = 210.dp).clip(RuntimeTheme.shapes.large)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        RuntimeChatBackground(style, Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.Center) {
            Surface(Modifier.align(Alignment.CenterHorizontally), shape = RuntimeTheme.shapes.small,
                color = RuntimeTheme.colorScheme.tertiaryContainer.copy(alpha = 0.94f)) {
                Text(stringResource(R.string.settings_chat_background_preview_title), Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = RuntimeTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(12.dp))
            PreviewBubble(stringResource(R.string.settings_chat_background_preview_user), true)
            Spacer(Modifier.height(10.dp))
            PreviewBubble(stringResource(R.string.settings_chat_background_preview_assistant), false)
        }
    }
}

@Composable
private fun ColumnScope.PreviewBubble(text: String, user: Boolean) {
    Surface(modifier = Modifier.align(if (user) Alignment.End else Alignment.Start).fillMaxWidth(if (user) 0.8f else 0.9f),
        shape = RuntimeTheme.shapes.medium,
        color = if (user) RuntimeTheme.colorScheme.secondaryContainer.copy(alpha = 0.94f) else Color.Transparent,
        contentColor = if (user) RuntimeTheme.colorScheme.onSecondaryContainer else RuntimeTheme.colorScheme.onSurface) {
        Text(text, Modifier.padding(12.dp), style = RuntimeTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
