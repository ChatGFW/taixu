package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.datastore.GuiSecretMeta
import top.wkbin.taixu.core.datastore.GuiSecretVault
import top.wkbin.taixu.core.datastore.PhoneAgentEndpoint
import top.wkbin.taixu.core.datastore.TwinPhonePipMode
import top.wkbin.taixu.core.datastore.TwinPhonePreferences
import top.wkbin.taixu.core.tools.AgentModelConnectionTester
import top.wkbin.taixu.harness.skill.PhoneSkillRecord
import top.wkbin.taixu.harness.skill.PhoneSkillStore
import top.wkbin.taixu.runtime.gui.GuiSafetyMode
import top.wkbin.taixu.runtime.gui.GuiSafetyUnlocks
import top.wkbin.taixu.runtime.gui.HostGuiController
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSettingsScaffold
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.wkbin.taixu.ui.settings.LocalizedText as Text
class PhoneAgentSettingsViewModel(
    private val preferences: AgentPreferences,
    private val connectionTester: AgentModelConnectionTester,
    private val skillStore: PhoneSkillStore? = null,
    private val guiController: HostGuiController? = null,
    private val secretVault: GuiSecretVault? = null,
    private val twinPhonePreferences: TwinPhonePreferences? = null,
) : ViewModel() {
    val config: Flow<PhoneAgentEndpoint> = preferences.phoneAgentConfig
    val pipMode: Flow<TwinPhonePipMode> = twinPhonePreferences?.pipMode ?: kotlinx.coroutines.flow.flowOf(TwinPhonePipMode.TASK_ONLY)
    val secrets: StateFlow<List<GuiSecretMeta>> = secretVault?.entries ?: MutableStateFlow(emptyList())
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()
    private val _skills = MutableStateFlow(skillStore?.listAll().orEmpty())
    val skills: StateFlow<List<PhoneSkillRecord>> = _skills.asStateFlow()
    private val _safetyMode = MutableStateFlow(guiController?.safetyGate?.mode ?: GuiSafetyMode.TASK)
    val safetyMode: StateFlow<GuiSafetyMode> = _safetyMode.asStateFlow()
    private val _safetyUnlocks = MutableStateFlow(guiController?.safetyGate?.unlocks ?: GuiSafetyUnlocks())
    val safetyUnlocks: StateFlow<GuiSafetyUnlocks> = _safetyUnlocks.asStateFlow()

    fun setSafetyMode(mode: GuiSafetyMode) {
        if (guiController?.safetyGate?.configure(newMode = mode) != false) {
            _safetyMode.value = mode
        }
    }

    fun setSafetyUnlocks(unlocks: GuiSafetyUnlocks) {
        if (guiController?.safetyGate?.configure(newUnlocks = unlocks) != false) {
            _safetyUnlocks.value = unlocks
        }
    }

    fun setPipMode(mode: TwinPhonePipMode) {
        viewModelScope.launch { twinPhonePreferences?.setPipMode(mode) }
    }

    fun refreshSkills() { _skills.value = skillStore?.listAll().orEmpty() }
    fun acceptDraft(name: String) { skillStore?.acceptDraft(name); refreshSkills() }
    fun disableSkill(name: String) { skillStore?.disable(name); refreshSkills() }
    fun restoreSkill(name: String) { skillStore?.restore(name); refreshSkills() }
    fun deleteSkill(name: String) { skillStore?.delete(name); refreshSkills() }
    fun readSkillBody(name: String): String? = skillStore?.readBody(name)

    fun save(value: PhoneAgentEndpoint) {
        viewModelScope.launch { preferences.setPhoneAgentConfig(value) }
    }

    fun saveGuiSecret(id: String, label: String, secret: String, onDone: (String?) -> Unit) {
        val vault = secretVault ?: run { onDone("凭据保险箱未初始化"); return }
        viewModelScope.launch {
            runCatching { vault.put(id, label, secret) }
                .onSuccess { onDone(null) }
                .onFailure { onDone(it.message ?: "保存凭据失败") }
        }
    }

    fun removeGuiSecret(id: String) {
        viewModelScope.launch { runCatching { secretVault?.remove(id) } }
    }

    fun test(baseUrl: String, model: String, apiKey: String, onResult: (String) -> Unit) {
        val error = phoneAgentConfigError(baseUrl, model, apiKey)
        if (error != null) {
            onResult(error)
            return
        }
        viewModelScope.launch {
            _testing.value = true
            val result = runCatching {
                connectionTester.test(baseUrl.trim(), model.trim(), apiKey.trim())
            }.fold(
                onSuccess = { "连接成功" },
                onFailure = { it.message?.take(180) ?: "连接失败，请检查接口地址、密钥与网络" },
            )
            _testing.value = false
            onResult(result)
        }
    }
}

@Composable
internal fun PhoneAgentSettingsEntry(
    onOpen: () -> Unit,
) {
    SettingsRow(
        icon = RuntimeIconName.Android,
        title = "手机操作模型",
        subtitle = "可选；不配则用聊天主模型代跑虚拟屏操作",
        onClick = onOpen, tonalIcon = true,
    )
}

@Composable
fun PhoneAgentSettingsScreen(
    onBack: () -> Unit,
    viewModel: PhoneAgentSettingsViewModel? = previewOrNull { koinViewModel() },
) {
    val saved by viewModel?.config?.collectAsStateWithLifecycle(PhoneAgentEndpoint()) ?: previewStateOf(PhoneAgentEndpoint())
    var baseUrl by remember(saved) { mutableStateOf(saved.baseUrl) }
    var model by remember(saved) { mutableStateOf(saved.model) }
    var apiKey by remember(saved) { mutableStateOf(saved.apiKey) }
    var message by remember { mutableStateOf<String?>(null) }
    val testing by viewModel?.testing?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    val skills by viewModel?.skills?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val guiSecrets by viewModel?.secrets?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val safetyMode by viewModel?.safetyMode?.collectAsStateWithLifecycle() ?: previewStateOf(GuiSafetyMode.TASK)
    val safetyUnlocks by viewModel?.safetyUnlocks?.collectAsStateWithLifecycle() ?: previewStateOf(GuiSafetyUnlocks())
    val pipMode by viewModel?.pipMode?.collectAsStateWithLifecycle(TwinPhonePipMode.TASK_ONLY) ?: previewStateOf(TwinPhonePipMode.TASK_ONLY)
    val context = androidx.compose.ui.platform.LocalContext.current
    var restrictedState by remember { mutableStateOf(RestrictedSettingsHelper.readState(context)) }
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel?.refreshSkills() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        restrictedState = RestrictedSettingsHelper.readState(context)
    }

    RuntimeSettingsScaffold(title = "手机操作模型", onBack = onBack) {
        item(key = "intro") {
            Text(
                "可选。填了就用这里的专用接口看画面、点击、滑动和输入；留空时 virtual_screen_task 自动用当前聊天主模型代跑（需支持看图）。两边凭证互不影响。",
                style = RuntimeTheme.typography.bodyMedium,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "fields") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RuntimeFilledTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("接口地址"),
                    placeholder = { Text("https://open.bigmodel.cn/api/paas/v4") },
                    supportingText = { Text("智谱开放平台用上面这个地址") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                RuntimeFilledTextField(
                    value = model,
                    onValueChange = { model = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("模型名"),
                    placeholder = { Text("autoglm-phone") },
                    supportingText = { Text("智谱的手机操作模型名是 autoglm-phone") },
                    singleLine = true,
                )
                RuntimeFilledTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("API 密钥"),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
            }
        }
        item(key = "actions") {
            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                RuntimeOutlinedButton(
                    onClick = { viewModel?.test(baseUrl, model, apiKey) { message = it } },
                    enabled = !testing,
                ) {
                    if (testing) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RuntimeCircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在测试…")
                        }
                    } else {
                        Text("测试连接")
                    }
                }
                RuntimeButton(
                    onClick = {
                        val error = phoneAgentConfigError(baseUrl, model, apiKey)
                        if (error != null) {
                            message = error
                        } else {
                            viewModel?.save(PhoneAgentEndpoint(baseUrl.trim(), model.trim(), apiKey.trim()))
                            message = "已保存。聊天主模型不会用到这里。"
                        }
                    },
                ) { Text("保存") }
            }
        }
        item(key = "clear") {
            RuntimeTextButton(
                onClick = {
                    baseUrl = ""
                    model = ""
                    apiKey = ""
                    viewModel?.save(PhoneAgentEndpoint())
                    message = "已清除"
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("清除") }
        }
        message?.let { notice ->
            item(key = "message") {
                NoticeBanner(text = notice, isError = phoneAgentConfigError(baseUrl, model, apiKey) == notice)
            }
        }
        RestrictedSettingsHelper.guidanceSummary(restrictedState)?.let { restrictedHint ->
            item(key = "restricted-settings") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NoticeBanner(text = restrictedHint, isError = true)
                    RuntimeOutlinedButton(
                        onClick = { RestrictedSettingsHelper.openAppDetails(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("前往应用信息 ⋮ → 允许受限制的设置") }
                }
            }
        }
        item(key = "gui-safety") {
            GuiSafetySettingsSection(
                mode = safetyMode,
                unlocks = safetyUnlocks,
                onSelectMode = { viewModel?.setSafetyMode(it) },
                onUpdateUnlocks = { viewModel?.setSafetyUnlocks(it) },
            )
        }
        item(key = "gui-secrets") {
            GuiSecretsSection(
                secrets = guiSecrets,
                onSaveSecret = { id, label, secret, onDone -> viewModel?.saveGuiSecret(id, label, secret, onDone) ?: onDone(null) },
                onDeleteSecret = { viewModel?.removeGuiSecret(it) },
            )
        }
        item(key = "phone-control-tools") {
            PhoneControlToolsSection(
                pipMode = pipMode,
                onSelectPipMode = { viewModel?.setPipMode(it) },
            )
        }
        item(key = "phone-skills") {
            PhoneSkillsSection(
                skills = skills,
                readBody = { viewModel?.readSkillBody(it) },
                onAcceptDraft = { viewModel?.acceptDraft(it) },
                onDisable = { viewModel?.disableSkill(it) },
                onRestore = { viewModel?.restoreSkill(it) },
                onDelete = { viewModel?.deleteSkill(it) },
            )
        }
    }
}

private fun phoneAgentConfigError(baseUrl: String, model: String, apiKey: String): String? {
    val url = baseUrl.trim()
    if (url.isBlank() || model.isBlank() || apiKey.isBlank()) return "接口地址、模型名和密钥都要填写"
    val local = url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")
    if (!url.startsWith("https://") && !local) return "外部接口必须使用 https://"
    return null
}
