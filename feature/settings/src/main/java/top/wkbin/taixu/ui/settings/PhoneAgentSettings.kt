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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.datastore.PhoneAgentEndpoint
import top.wkbin.taixu.core.datastore.TwinPhonePipMode
import top.wkbin.taixu.runtime.gui.GuiSafetyMode
import top.wkbin.taixu.runtime.gui.GuiSafetyUnlocks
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
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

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
    val journalRecovery by viewModel?.journalRecovery?.collectAsStateWithLifecycle() ?: previewStateOf(null)
    val guiSecrets by viewModel?.secrets?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val safetyMode by viewModel?.safetyMode?.collectAsStateWithLifecycle() ?: previewStateOf(GuiSafetyMode.TASK)
    val safetyUnlocks by viewModel?.safetyUnlocks?.collectAsStateWithLifecycle() ?: previewStateOf(GuiSafetyUnlocks())
    val virtualDisplayEnabled by viewModel?.virtualDisplayEnabled?.collectAsStateWithLifecycle(false) ?: previewStateOf(false)
    val pipMode by viewModel?.pipMode?.collectAsStateWithLifecycle(TwinPhonePipMode.TASK_ONLY) ?: previewStateOf(TwinPhonePipMode.TASK_ONLY)
    val localOcrEnabled by viewModel?.localOcrEnabled?.collectAsStateWithLifecycle() ?: previewStateOf(true)
    val localOcrStatus by viewModel?.localOcrStatus?.collectAsStateWithLifecycle() ?: previewStateOf("端侧 OCR 状态预览")
    val selfCheckRunning by viewModel?.selfCheckRunning?.collectAsStateWithLifecycle() ?: previewStateOf(false)
    val selfCheckReport by viewModel?.selfCheckReport?.collectAsStateWithLifecycle() ?: previewStateOf(null)
    val systemIntegration by viewModel?.systemIntegration?.collectAsStateWithLifecycle() ?: previewStateOf(PhoneAgentSettingsViewModel.SystemIntegrationUi())
    val context = androidx.compose.ui.platform.LocalContext.current
    var restrictedState by remember { mutableStateOf(RestrictedSettingsHelper.readState(context)) }
    androidx.compose.runtime.LaunchedEffect(Unit) { viewModel?.refreshSkills() }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        restrictedState = RestrictedSettingsHelper.readState(context)
        viewModel?.refreshSystemIntegration()
    }

    RuntimeSettingsScaffold(title = "手机操作模型", onBack = onBack) {
        item(key = "intro") {
            Text(
                "可选。填了就用这里的专用接口看画面、点击、滑动和输入；留空时 virtual_screen_task 自动用当前聊天主模型代跑（需支持看图）。两边凭证互不影响。",
                style = RuntimeTheme.typography.bodyMedium,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
        journalRecovery?.let { recovery ->
            item(key = "gui-journal-refusal") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NoticeBanner(text = recovery.refusal, isError = recovery.isBlocking)
                    RuntimeOutlinedButton(
                        onClick = { viewModel?.acknowledgeJournal() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val buttonText = when {
                            recovery.isStorageError -> "重试读取/恢复 GUI 任务日志"
                            recovery.isBlocking -> "确认异常并解除 GUI 任务日志锁定"
                            else -> "我已核对，清除提示"
                        }
                        Text(buttonText)
                    }
                }
            }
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
                virtualDisplayEnabled = virtualDisplayEnabled,
                onToggleVirtualDisplay = { viewModel?.setVirtualDisplayEnabled(it) },
                pipMode = pipMode,
                onSelectPipMode = { viewModel?.setPipMode(it) },
            )
        }
        item(key = "phone-self-check") {
            PhoneSelfCheckSection(
                localOcrEnabled = localOcrEnabled,
                localOcrStatus = localOcrStatus,
                selfCheckRunning = selfCheckRunning,
                selfCheckReport = selfCheckReport,
                onToggleLocalOcr = { viewModel?.setLocalOcrEnabled(it) },
                onRunSelfCheck = { mode, profile -> viewModel?.runSelfCheck(mode, profile) },
            )
        }
        item(key = "phone-system-integration") {
            PhoneSystemIntegrationSection(
                noticeEnabled = systemIntegration.noticeEnabled,
                noticeGranted = systemIntegration.noticeGranted,
                noticeStatus = systemIntegration.noticeStatus,
                silentAudioEnabled = systemIntegration.silentAudioEnabled,
                silentAudioStatus = systemIntegration.silentAudioStatus,
                onToggleNoticeInbox = { viewModel?.setNoticeInboxEnabled(it) },
                onClearNoticeInbox = { viewModel?.clearNoticeInbox() },
                onToggleSilentAudio = { viewModel?.setSilentAudioEnabled(it) },
            )
        }
        item(key = "lightweight-ai") {
            LightweightAiSection()
        }
        item(key = "phone-skills") {
            PhoneSkillsSection(
                skills = skills,
                readBody = { viewModel?.readSkillBody(it) },
                onAcceptDraft = { viewModel?.acceptDraft(it) },
                onDisable = { viewModel?.disableSkill(it) },
                onRestore = { viewModel?.restoreSkill(it) },
                onDelete = { viewModel?.deleteSkill(it) },
                readScript = { viewModel?.readSkillScript(it) },
                onRenameParam = { skillName, oldName, newName ->
                    viewModel?.renameSkillParameter(skillName, oldName, newName)
                        ?: Result.failure(IllegalStateException("未绑定视图模型"))
                },
                onExportBundleJson = { viewModel?.exportSkillBundleJson() ?: Result.failure(IllegalStateException("未绑定视图模型")) },
                onImportBundleJson = { raw -> viewModel?.importSkillBundleJson(raw) ?: Result.failure(IllegalStateException("未绑定视图模型")) },
            )
        }
    }
}
