package top.wkbin.taixu.ui.chat

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

/**
 * 语音转文字配置与引擎引导弹窗：
 * 1. 国行手机通常未预装系统 RecognitionService，可在此直接填写 OpenAI 兼容语音转写接口（如硅基流动 SenseVoiceSmall）；
 * 2. 如需使用系统自带语音识别，可直接一键跳转系统「语音输入」设置页选择/安装引擎。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceRecognitionSetupDialog(
    initial: LightweightAiConfig,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onSave: (baseUrl: String, model: String, apiKey: String) -> Unit,
) {
    val context = LocalContext.current
    var baseUrl by remember(initial) { mutableStateOf(initial.sttBaseUrl) }
    var model by remember(initial) { mutableStateOf(initial.sttModel) }
    var apiKey by remember(initial) { mutableStateOf(initial.sttApiKey) }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配置长按语音转文字") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "多数国行系统未预装标准系统语音服务（RecognitionService）。配置任意 OpenAI 兼容 /v1/audio/transcriptions 接口即可免安装使用：",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PresetChip("硅基流动 SenseVoice") {
                        baseUrl = "https://api.siliconflow.cn/v1"
                        model = "FunAudioLLM/SenseVoiceSmall"
                    }
                    PresetChip("OpenAI Whisper") {
                        baseUrl = "https://api.openai.com/v1"
                        model = "whisper-1"
                    }
                }
                RuntimeFilledTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = "OpenAI v1 Base URL",
                    placeholder = { Text("https://api.siliconflow.cn/v1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                RuntimeFilledTextField(
                    value = model,
                    onValueChange = { model = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = "语音模型名",
                    placeholder = { Text("FunAudioLLM/SenseVoiceSmall") },
                    singleLine = true,
                )
                RuntimeFilledTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = "API Key（AES-GCM 加密保存）",
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeOutlinedButton(
                        onClick = { openSystemVoiceInputSettings(context) },
                    ) {
                        Text("系统语音输入设置")
                    }
                    if (initial.hasRemoteStt || baseUrl.isNotBlank() || model.isNotBlank()) {
                        RuntimeTextButton(onClick = onClear) {
                            Text("改回系统默认")
                        }
                    }
                }
            }
        },
        dismissButton = {
            RuntimeTextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            RuntimeButton(onClick = { onSave(baseUrl, model, apiKey) }) { Text("保存") }
        },
    )
}

@Composable
private fun PresetChip(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RuntimeTheme.shapes.small,
        color = RuntimeTheme.colorScheme.secondaryContainer,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = RuntimeTheme.typography.labelSmall,
            color = RuntimeTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

private fun openSystemVoiceInputSettings(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        val launched = runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.isSuccess
        if (launched) return
    }
    Toast.makeText(context, "请在系统设置中搜索“语音输入”选择识别引擎", Toast.LENGTH_LONG).show()
}
