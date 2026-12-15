package top.wkbin.taixu.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.datastore.GuiSecretMeta
import top.wkbin.taixu.core.datastore.GuiSecretVault
import top.wkbin.taixu.core.datastore.PhoneAgentEndpoint
import top.wkbin.taixu.core.datastore.TwinPhonePipMode
import top.wkbin.taixu.core.datastore.TwinPhonePreferences
import top.wkbin.taixu.core.tools.AgentModelConnectionTester
import top.wkbin.taixu.harness.skill.PhoneSkillBundleCodec
import top.wkbin.taixu.harness.skill.PhoneSkillRecord
import top.wkbin.taixu.harness.skill.PhoneSkillScript
import top.wkbin.taixu.harness.skill.PhoneSkillStore
import top.wkbin.taixu.runtime.BackgroundAudioKeepAlive
import top.wkbin.taixu.runtime.gui.GuiSafetyMode
import top.wkbin.taixu.runtime.gui.GuiSafetyUnlocks
import top.wkbin.taixu.runtime.gui.GuiTaskJournal
import top.wkbin.taixu.runtime.gui.GuiTaskJournalStore
import top.wkbin.taixu.runtime.gui.HostGuiController
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrRegistry
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckMode
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckProfile
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckReport
import top.wkbin.taixu.runtime.gui.selfcheck.PhoneSelfCheckRunner
import top.wkbin.taixu.runtime.notice.NoticeInboxCenter
import top.wkbin.taixu.runtime.virtualdisplay.TwinPhonePresence
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator

class PhoneAgentSettingsViewModel(
    private val preferences: AgentPreferences,
    private val connectionTester: AgentModelConnectionTester,
    private val skillStore: PhoneSkillStore? = null,
    private val guiController: HostGuiController? = null,
    private val secretVault: GuiSecretVault? = null,
    private val twinPhonePreferences: TwinPhonePreferences? = null,
    private val virtualDisplayCoordinator: VirtualDisplayCoordinator? = null,
    private val selfCheckRunner: PhoneSelfCheckRunner? = null,
    private val appContext: Context? = null,
) : ViewModel() {

    data class JournalRecoveryUi(
        val refusal: String,
        val token: String?,
        val isStorageError: Boolean,
        val isBlocking: Boolean = true,
    )

    val config: Flow<PhoneAgentEndpoint> = preferences.phoneAgentConfig
    val virtualDisplayEnabled: Flow<Boolean> = twinPhonePreferences?.virtualDisplayEnabled ?: flowOf(false)
    val pipMode: Flow<TwinPhonePipMode> = twinPhonePreferences?.pipMode ?: flowOf(TwinPhonePipMode.TASK_ONLY)
    val secrets: StateFlow<List<GuiSecretMeta>> = secretVault?.entries ?: MutableStateFlow(emptyList())
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()
    private val _skills = MutableStateFlow(skillStore?.listAll().orEmpty())
    val skills: StateFlow<List<PhoneSkillRecord>> = _skills.asStateFlow()
    private val taskJournal: GuiTaskJournalStore? by lazy { skillStore?.openTaskJournal() }
    private val _journalRecovery = MutableStateFlow<JournalRecoveryUi?>(null)
    val journalRecovery: StateFlow<JournalRecoveryUi?> = _journalRecovery.asStateFlow()
    private val _safetyMode = MutableStateFlow(guiController?.safetyGate?.mode ?: GuiSafetyMode.TASK)
    val safetyMode: StateFlow<GuiSafetyMode> = _safetyMode.asStateFlow()
    private val _safetyUnlocks = MutableStateFlow(guiController?.safetyGate?.unlocks ?: GuiSafetyUnlocks())
    val safetyUnlocks: StateFlow<GuiSafetyUnlocks> = _safetyUnlocks.asStateFlow()
    private val _localOcrEnabled = MutableStateFlow(GuiLocalOcrRegistry.isEnabled())
    val localOcrEnabled: StateFlow<Boolean> = _localOcrEnabled.asStateFlow()
    private val _localOcrStatus = MutableStateFlow(GuiLocalOcrRegistry.statusSummary())
    val localOcrStatus: StateFlow<String> = _localOcrStatus.asStateFlow()
    private val _selfCheckRunning = MutableStateFlow(false)
    val selfCheckRunning: StateFlow<Boolean> = _selfCheckRunning.asStateFlow()
    private val _selfCheckReport = MutableStateFlow<PhoneSelfCheckReport?>(null)
    val selfCheckReport: StateFlow<PhoneSelfCheckReport?> = _selfCheckReport.asStateFlow()

    data class SystemIntegrationUi(
        val noticeEnabled: Boolean = false,
        val noticeGranted: Boolean = false,
        val noticeStatus: String = "未启用",
        val silentAudioEnabled: Boolean = false,
        val silentAudioStatus: String = "未启用",
    )

    private val _systemIntegration = MutableStateFlow(SystemIntegrationUi())
    val systemIntegration: StateFlow<SystemIntegrationUi> = _systemIntegration.asStateFlow()

    init {
        appContext?.let { ctx ->
            GuiLocalOcrRegistry.initialize(ctx)
            NoticeInboxCenter.initialize(ctx)
            BackgroundAudioKeepAlive.initialize(ctx)
            _localOcrEnabled.value = GuiLocalOcrRegistry.isEnabled()
            _localOcrStatus.value = GuiLocalOcrRegistry.statusSummary()
            refreshSystemIntegration()
        }
    }

    fun refreshSystemIntegration() {
        val ctx = appContext ?: return
        _systemIntegration.value = SystemIntegrationUi(
            noticeEnabled = NoticeInboxCenter.isEnabled(),
            noticeGranted = NoticeInboxCenter.isListenerGranted(ctx),
            noticeStatus = NoticeInboxCenter.statusSummary(ctx),
            silentAudioEnabled = BackgroundAudioKeepAlive.isEnabled(),
            silentAudioStatus = BackgroundAudioKeepAlive.statusSummary(),
        )
    }

    fun setNoticeInboxEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        NoticeInboxCenter.setEnabled(ctx, enabled)
        refreshSystemIntegration()
    }

    fun clearNoticeInbox() {
        NoticeInboxCenter.clear()
        refreshSystemIntegration()
    }

    fun setSilentAudioEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        BackgroundAudioKeepAlive.setEnabled(ctx, enabled)
        refreshSystemIntegration()
    }

    fun setLocalOcrEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        GuiLocalOcrRegistry.setEnabled(ctx, enabled)
        _localOcrEnabled.value = GuiLocalOcrRegistry.isEnabled()
        _localOcrStatus.value = GuiLocalOcrRegistry.statusSummary()
    }

    fun runSelfCheck(
        mode: PhoneSelfCheckMode,
        profile: PhoneSelfCheckProfile = PhoneSelfCheckProfile.FULL,
    ) {
        val runner = selfCheckRunner ?: return
        if (_selfCheckRunning.value) return
        viewModelScope.launch {
            _selfCheckRunning.value = true
            try {
                _selfCheckReport.value = runner.run(mode, profile)
            } finally {
                _selfCheckRunning.value = false
            }
        }
    }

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

    fun setVirtualDisplayEnabled(enabled: Boolean) {
        viewModelScope.launch {
            twinPhonePreferences?.setVirtualDisplayEnabled(enabled)
            if (!enabled) {
                TwinPhonePresence.unpinMini()
                TwinPhonePresence.setPhoneSurfaceOpen(false)
                runCatching { virtualDisplayCoordinator?.closeAllSessions() }
            }
        }
    }

    private fun readJournalRecovery(): JournalRecoveryUi? {
        val store = taskJournal ?: return null
        val refusal = store.checkRefusal()
        val notice = if (refusal == null) store.interruptionNotice() else null
        val message = refusal ?: notice ?: return null
        val status = store.status()
        return JournalRecoveryUi(
            refusal = message,
            token = status.batchToken,
            isStorageError = status.state == GuiTaskJournal.State.ERROR,
            isBlocking = refusal != null,
        )
    }

    fun refreshSkills() {
        _skills.value = skillStore?.listAll().orEmpty()
        _journalRecovery.value = readJournalRecovery()
    }

    fun acknowledgeJournal() {
        val store = taskJournal ?: return
        val current = readJournalRecovery()
        if (current?.isStorageError == true) {
            store.retryStorage()
        } else {
            current?.token?.let { store.acknowledge(it) }
        }
        _journalRecovery.value = readJournalRecovery()
    }

    fun acceptDraft(name: String) { skillStore?.acceptDraft(name); refreshSkills() }
    fun disableSkill(name: String) { skillStore?.disable(name); refreshSkills() }
    fun restoreSkill(name: String) { skillStore?.restore(name); refreshSkills() }
    fun deleteSkill(name: String) { skillStore?.delete(name); refreshSkills() }
    fun readSkillBody(name: String): String? = skillStore?.readBody(name)
    fun readSkillScript(name: String): PhoneSkillScript? = skillStore?.readScript(name)

    fun renameSkillParameter(skillName: String, oldName: String, newName: String): Result<PhoneSkillScript> =
        (skillStore?.renameScriptParameter(skillName, oldName, newName)
            ?: Result.failure(IllegalStateException("技能存储未就绪")))
            .also { if (it.isSuccess) refreshSkills() }

    fun exportSkillBundleJson(): Result<String> =
        skillStore?.let { PhoneSkillBundleCodec.exportJson(it) }
            ?: Result.failure(IllegalStateException("技能存储未就绪"))

    fun importSkillBundleJson(raw: String): Result<String> =
        (skillStore?.let { store ->
            PhoneSkillBundleCodec.importJson(store, raw).map { rep ->
                "已安全导入 ${rep.importedNames.size} 个草稿技能（跳过 ${rep.skipped.size} 个）"
            }
        } ?: Result.failure(IllegalStateException("技能存储未就绪"))).also { if (it.isSuccess) refreshSkills() }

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

internal fun phoneAgentConfigError(baseUrl: String, model: String, apiKey: String): String? {
    val url = baseUrl.trim()
    if (url.isBlank() || model.isBlank() || apiKey.isBlank()) return "接口地址、模型名和密钥都要填写"
    val local = url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")
    if (!url.startsWith("https://") && !local) return "外部接口必须使用 https://"
    return null
}
