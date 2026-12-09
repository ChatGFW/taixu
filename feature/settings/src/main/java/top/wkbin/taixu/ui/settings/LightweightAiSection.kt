package top.wkbin.taixu.ui.settings

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.core.datastore.LightweightAiPreferences
import top.wkbin.taixu.core.datastore.VadSensitivity
import top.wkbin.taixu.harness.memory.EmbeddingEndpointConfig
import top.wkbin.taixu.harness.memory.EmbeddingTestResult
import top.wkbin.taixu.harness.memory.MemoryVectorIndex
import top.wkbin.taixu.harness.memory.OpenAiCompatibleEmbeddingProvider
import top.wkbin.taixu.harness.memory.VectorIndexStats
import top.wkbin.taixu.runtime.audio.VoiceCaptureController
import top.wkbin.taixu.runtime.audio.VoiceVadSnapshot
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeOverlayDropdownPreference
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

@Composable
internal fun LightweightAiSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = previewOrNull { koinInject<LightweightAiPreferences>() }
    val voiceController = previewOrNull { koinInject<VoiceCaptureController>() }
    val vectorIndex = previewOrNull { koinInject<MemoryVectorIndex>() }
    val embeddingProvider = previewOrNull { koinInject<OpenAiCompatibleEmbeddingProvider>() }

    val config by preferences?.config?.collectAsStateWithLifecycle(LightweightAiConfig())
        ?: previewStateOf(LightweightAiConfig())
    val vadSnapshot by voiceController?.snapshot?.collectAsStateWithLifecycle()
        ?: previewStateOf(VoiceVadSnapshot())

    var vectorStats by remember { mutableStateOf(VectorIndexStats(0, "")) }
    var showEmbeddingDialog by remember { mutableStateOf(false) }
    var showSttDialog by remember { mutableStateOf(false) }

    LaunchedEffect(vectorIndex, config.hybridMemoryEnabled, config.embeddingBaseUrl, config.embeddingModel) {
        if (vectorIndex != null) {
            vectorStats = vectorIndex.stats()
        }
    }

    DisposableEffect(voiceController) {
        onDispose { voiceController?.stop() }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scope.launch { preferences?.setVadEnabled(true) }
        } else {
            Toast.makeText(context, "未授予麦克风权限，轻量语音 VAD 保持关闭", Toast.LENGTH_LONG).show()
            scope.launch { preferences?.setVadEnabled(false) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeSectionTitle("语音检测与记忆召回")

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (config.hasRemoteStt) {
                        "长按小猫语音转文字：已绑定云端模型（${config.sttModel}）"
                    } else {
                        "长按小猫语音转文字：使用系统语音服务（若提示不可用可点此配置云端接口）"
                    },
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeOutlinedButton(onClick = { showSttDialog = true }) {
                        Text(if (config.hasRemoteStt) "修改语音转写接口" else "配置语音转文字")
                    }
                }
            }
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.VolumeOn,
                title = "轻量语音活动检测（VAD）",
                subtitle = "检测你是否在说话",
                checked = config.vadEnabled,
                change = { enabled ->
                    if (!enabled) {
                        voiceController?.stop()
                        scope.launch { preferences?.setVadEnabled(false) }
                    } else if (voiceController?.hasRecordPermission() == true) {
                        scope.launch { preferences?.setVadEnabled(true) }
                    } else {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
            )
            if (config.vadEnabled) {
                val sensitivities = VadSensitivity.entries
                RuntimeOverlayDropdownPreference(
                    items = sensitivities.map { resolveLegacyString(it.label) },
                    selectedIndex = sensitivities.indexOf(config.vadSensitivity).coerceAtLeast(0),
                    title = resolveLegacyString("VAD 检测灵敏度"),
                    summary = resolveLegacyString("灵敏适合安静近讲；抗噪提高信噪比与频带门槛"),
                    startAction = { SettingsRowIcon(RuntimeIconName.Tune) },
                    onSelectedIndexChange = { idx ->
                        scope.launch { preferences?.setVadSensitivity(sensitivities[idx]) }
                    },
                )
                ToggleRow(
                    icon = RuntimeIconName.Chat,
                    title = "朗读时说话自动打断（Barge-in）",
                    subtitle = "朗读回复时，一开口就停止播报",
                    checked = config.vadBargeInTts,
                    change = { enabled -> scope.launch { preferences?.setVadBargeInTts(enabled) } },
                )
            }
        }

        if (config.vadEnabled) {
            RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val statusLine = if (vadSnapshot.running) {
                        val stateText = if (vadSnapshot.speaking) "检测到人声" else "静音监听中"
                        String.format(
                            Locale.US,
                            "%s｜电平 %.1f dB｜底噪 %.1f dB｜已捕获 %d 段（末段 %d ms）",
                            stateText,
                            vadSnapshot.levelDb,
                            vadSnapshot.noiseFloorDb,
                            vadSnapshot.utteranceCount,
                            vadSnapshot.lastUtteranceMs,
                        )
                    } else {
                        "仅在测试或朗读时使用麦克风"
                    }
                    Text(
                        statusLine,
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    vadSnapshot.lastError?.let { err ->
                        NoticeBanner(text = err, isError = true)
                    }
                    RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                        RuntimeOutlinedButton(
                            onClick = {
                                val controller = voiceController ?: return@RuntimeOutlinedButton
                                if (vadSnapshot.running) {
                                    controller.stop()
                                } else if (controller.hasRecordPermission()) {
                                    controller.start(sensitivity = config.vadSensitivity)
                                } else {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                        ) {
                            Text(if (vadSnapshot.running) "停止麦克风测试" else "实时测试麦克风 VAD")
                        }
                    }
                }
            }
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (config.hasRemoteStt) {
                        "长按小猫语音转文字：已绑定云端模型（${config.sttModel}）"
                    } else {
                        "长按小猫语音转文字：使用系统语音服务（若提示不可用可点此配置云端接口）"
                    },
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeOutlinedButton(onClick = { showSttDialog = true }) {
                        Text(if (config.hasRemoteStt) "修改语音转写接口" else "配置语音转文字")
                    }
                }
            }
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.Search,
                title = "智能记忆召回",
                subtitle = if (!config.hybridMemoryEnabled) {
                    "已关闭，仅按关键词召回"
                } else if (config.hasRemoteEmbedding) {
                    "已启用（${config.embeddingModel}）"
                } else {
                    "已启用（缓存 ${vectorStats.entryCount} 条）"
                },
                checked = config.hybridMemoryEnabled,
                change = { enabled -> scope.launch { preferences?.setHybridMemoryEnabled(enabled) } },
            )
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "可选：配置 Embedding 接口提升召回效果。",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeButton(onClick = { showEmbeddingDialog = true }) {
                        Text(if (config.hasRemoteEmbedding) "修改 Embedding 端点" else "配置 Embedding 端点")
                    }
                    RuntimeOutlinedButton(
                        onClick = {
                            scope.launch {
                                vectorIndex?.clear()
                                vectorStats = vectorIndex?.stats() ?: VectorIndexStats(0, "")
                                Toast.makeText(context, "已清空本地向量索引缓存", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Text("清空向量缓存")
                    }
                }
            }
        }
    }

    if (showEmbeddingDialog) {
        EmbeddingEndpointDialog(
            initial = config,
            onTest = { baseUrl, model, apiKey ->
                embeddingProvider?.testConnection(
                    EmbeddingEndpointConfig(baseUrl = baseUrl, model = model, apiKey = apiKey),
                ) ?: EmbeddingTestResult(ok = false, message = "Embedding 客户端未初始化")
            },
            onDismiss = { showEmbeddingDialog = false },
            onClear = {
                scope.launch {
                    preferences?.clearEmbeddingConfig()
                    vectorIndex?.clear()
                    vectorStats = vectorIndex?.stats() ?: VectorIndexStats(0, "")
                }
                showEmbeddingDialog = false
            },
            onSave = { baseUrl, model, apiKey ->
                scope.launch {
                    preferences?.setEmbeddingConfig(baseUrl, model, apiKey)
                    vectorIndex?.clear()
                    vectorStats = vectorIndex?.stats() ?: VectorIndexStats(0, "")
                }
                showEmbeddingDialog = false
            },
        )
    }

    if (showSttDialog) {
        VoiceSttConfigDialog(
            initial = config,
            onDismiss = { showSttDialog = false },
            onClear = {
                scope.launch { preferences?.clearSttConfig() }
                showSttDialog = false
            },
            onSave = { baseUrl, model, apiKey ->
                scope.launch { preferences?.setSttConfig(baseUrl, model, apiKey) }
                showSttDialog = false
            },
        )
    }
}

@Composable
private fun EmbeddingEndpointDialog(
    initial: LightweightAiConfig,
    onTest: suspend (baseUrl: String, model: String, apiKey: String) -> EmbeddingTestResult,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onSave: (baseUrl: String, model: String, apiKey: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var baseUrl by remember(initial) { mutableStateOf(initial.embeddingBaseUrl) }
    var model by remember(initial) { mutableStateOf(initial.embeddingModel) }
    var apiKey by remember(initial) { mutableStateOf(initial.embeddingApiKey) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<EmbeddingTestResult?>(null) }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("配置远程 Embedding（可选）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RuntimeFilledTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it; testResult = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("OpenAI v1 Base URL"),
                    placeholder = { Text("https://api.siliconflow.cn/v1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                RuntimeFilledTextField(
                    value = model,
                    onValueChange = { model = it; testResult = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("Embedding 模型名"),
                    placeholder = { Text("BAAI/bge-m3") },
                    singleLine = true,
                )
                RuntimeFilledTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; testResult = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("API Key（AES-GCM 加密保存）"),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                testResult?.let { result ->
                    NoticeBanner(text = result.message, isError = !result.ok)
                }
                RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                    RuntimeOutlinedButton(
                        enabled = !testing,
                        onClick = {
                            scope.launch {
                                testing = true
                                testResult = null
                                try {
                                    testResult = onTest(baseUrl, model, apiKey)
                                } finally {
                                    testing = false
                                }
                            }
                        },
                    ) {
                        Text(if (testing) "正在测试…" else "测试连接")
                    }
                    RuntimeTextButton(enabled = !testing, onClick = onClear) {
                        Text("清除配置")
                    }
                }
            }
        },
        dismissButton = {
            RuntimeTextButton(enabled = !testing, onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            RuntimeButton(enabled = !testing, onClick = { onSave(baseUrl, model, apiKey) }) { Text("保存") }
        },
    )
}
