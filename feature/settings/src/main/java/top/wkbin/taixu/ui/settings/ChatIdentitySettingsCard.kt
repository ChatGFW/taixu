package top.wkbin.taixu.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import top.wkbin.taixu.ui.miuix.*
import top.yukonga.miuix.kmp.basic.Text
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.model.ChatIdentityStyle
import top.wkbin.taixu.feature.settings.R
import top.wkbin.taixu.ui.components.*

@Composable
internal fun ChatIdentitySettingsCard(viewModel: ChatIdentitySettingsViewModel? = previewOrNull { koinViewModel() }) {
    val saved by viewModel?.style?.collectAsStateWithLifecycle() ?: previewStateOf(ChatIdentityStyle())
    val busy by viewModel?.busy?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    val failed by viewModel?.failed?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    val cropBitmap by viewModel?.cropBitmap?.collectAsStateWithLifecycle() ?: previewStateOf(null)
    var name by rememberSaveable { mutableStateOf(saved.name) }
    LaunchedEffect(saved.name) { name = saved.name }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel?.chooseImage(it) }
    }
    cropBitmap?.let { bitmap ->
        AvatarCropDialog(bitmap, busy, failed, onDismiss = { viewModel?.cancelCrop() },
            onConfirm = { viewModel?.confirmCrop(it) })
    }
    val nameChanged = name.isNotBlank() && ChatIdentityStyle(name).normalized().name != saved.name
    PersonalizationSection(stringResource(R.string.settings_chat_identity_title)) {
        PreferenceSurface(first = true, last = true) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !busy) {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        RuntimeChatIdentityAvatar(48.dp, saved)
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(18.dp)
                                .background(RuntimeTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            RuntimeIcon(RuntimeIconName.Camera, Modifier.size(10.dp), RuntimeTheme.colorScheme.onPrimary)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(saved.name, style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
                        Text(
                            stringResource(R.string.settings_chat_identity_description),
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (saved != ChatIdentityStyle()) {
                        RuntimeTextButton(
                            onClick = { viewModel?.reset() },
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(stringResource(R.string.settings_chat_identity_reset), style = RuntimeTheme.typography.labelMedium)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RuntimeFilledTextField(
                        value = name,
                        onValueChange = { value ->
                            if (value.codePointCount(0, value.length) <= ChatIdentityStyle.MAX_NAME_LENGTH) name = value
                        },
                        labelText = stringResource(R.string.settings_chat_identity_name),
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    )
                    if (nameChanged) {
                        RuntimeButton(
                            onClick = { viewModel?.setName(name) },
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.settings_chat_identity_save))
                        }
                    }
                }
                if (failed) {
                    Text(
                        stringResource(R.string.settings_chat_identity_error),
                        color = RuntimeTheme.colorScheme.error,
                        style = RuntimeTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
