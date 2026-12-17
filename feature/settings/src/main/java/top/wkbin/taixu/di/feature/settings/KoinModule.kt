package top.wkbin.taixu.di.feature.settings

import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import top.wkbin.taixu.ui.settings.AppManagementViewModel
import top.wkbin.taixu.ui.settings.ChatBackgroundSettingsViewModel
import top.wkbin.taixu.ui.settings.ChatIdentitySettingsViewModel
import top.wkbin.taixu.ui.settings.FirstResponseTimeoutViewModel
import top.wkbin.taixu.ui.settings.FtpSettingsViewModel
import top.wkbin.taixu.ui.settings.LocalBackupViewModel
import top.wkbin.taixu.ui.settings.LocalLlmViewModel
import top.wkbin.taixu.ui.settings.McpCatalogViewModel
import top.wkbin.taixu.ui.settings.McpClientSettingsViewModel
import top.wkbin.taixu.ui.settings.McpToolPolicyViewModel
import top.wkbin.taixu.ui.settings.ModelGroupsViewModel
import top.wkbin.taixu.ui.settings.PackagedPluginsViewModel
import top.wkbin.taixu.ui.settings.PackagedWebPluginSources
import top.wkbin.taixu.ui.settings.PhoneAgentSettingsViewModel
import top.wkbin.taixu.ui.settings.RemotePluginsViewModel
import top.wkbin.taixu.ui.settings.RemoteServerViewModel
import top.wkbin.taixu.ui.settings.SettingsViewModel
import top.wkbin.taixu.ui.settings.SponsorListRepository
import top.wkbin.taixu.ui.settings.SponsorListViewModel
import top.wkbin.taixu.ui.settings.SshSettingsViewModel
import top.wkbin.taixu.ui.settings.StorageUsageViewModel
import top.wkbin.taixu.ui.settings.ThemePaletteViewModel
import top.wkbin.taixu.ui.settings.ToolCenterViewModel
import top.wkbin.taixu.ui.settings.ToolDetailViewModel
import top.wkbin.taixu.ui.settings.WebPluginsViewModel
import top.wkbin.taixu.ui.settings.stats.StatsRepository
import top.wkbin.taixu.ui.settings.stats.StatsViewModel

/** Dependency registrations owned by the feature:settings module. */
val featureSettingsModule = module {
    viewModel { RemotePluginsViewModel(get(), get(), get(), get()) }
    single { PackagedWebPluginSources(get(), get(), get(), get()) }
    viewModel { WebPluginsViewModel(repository = get()) }
    viewModel { ThemePaletteViewModel(get()) }
    viewModel { ChatBackgroundSettingsViewModel(get(), get()) }
    viewModel { ChatIdentitySettingsViewModel(get(), get(org.koin.core.qualifier.named("chatIdentityImages"))) }
    viewModel { PackagedPluginsViewModel(get(), get(), get()) }
    viewModel { McpClientSettingsViewModel(get()) }
    viewModel { McpToolPolicyViewModel(get(), get()) }
    viewModel { ModelGroupsViewModel(groupRepository = get(), modelRepository = get()) }
    viewModel { RemoteServerViewModel(get(), get()) }
    viewModel { LocalBackupViewModel(context = get(), service = get()) }
    viewModel<AppManagementViewModel> { AppManagementViewModel(repository = get(), appManager = get()) }
    viewModel {
        PhoneAgentSettingsViewModel(
            preferences = get(),
            connectionTester = get(),
            skillStore = getOrNull(),
            guiController = getOrNull(),
            secretVault = getOrNull(),
            twinPhonePreferences = getOrNull(),
            virtualDisplayCoordinator = getOrNull(),
            selfCheckRunner = getOrNull(),
            appContext = getOrNull(),
        )
    }
    viewModel { FirstResponseTimeoutViewModel(preferences = get()) }

    viewModel<FtpSettingsViewModel> {
        FtpSettingsViewModel(
            context = get(),
            linuxRuntime = get(),
            preferences = get(),
            sshPreferences = get(),
            manager = get(),
        )
    }

    viewModel<LocalLlmViewModel> {
        LocalLlmViewModel(
            context = get(),
            localLlmManager = get(),
            toolManager = get(),
            linuxRuntime = get(),
            aiModelRepository = get(),
        )
    }

    viewModel<SettingsViewModel> {
        SettingsViewModel(
            application = get(),
            logger = get(),
            appearancePreferences = get(),
            terminalPreferences = get(),
            runtimePreferences = get(),
            agentPreferences = get(),
            firstUseGuidePreferences = get(),
            providerRepository = get(),
            aiModelDao = get(),
            modelDiscovery = get(),
            providerCatalogRepository = get(),
            connectionTester = get(),
            privilegeManager = get(),
            mcpManager = get(),
            linuxRuntime = get(),
            pathManager = get(),
            linuxEnvironmentManager = get(),
            appUpdateManager = get(),
            subagentRepository = get(),
            agentSkillRepository = get(),
            mcpServerRepository = get(),
            mcpOAuthCoordinator = get(),
            mcpOAuthCredentials = get(),
            storageMountBindingRepository = get(),
            approvalRepository = get(),
            sessionDao = get(),
            toolManager = get(),
            quickPhraseRepository = get(),
            profileWriter = get(),
            profileBackupCodec = get(),
            webChatBridgeServer = get(),
            browserPrefs = get(),
            agentServerPreferences = get(),
            translationManager = get(),
            skillInstallationManager = getOrNull(),
            clawHubClient = getOrNull(),
            privilegedSelfUpdater = getOrNull(),
            providerOAuthManager = getOrNull(),
        )
    }

    single<SponsorListRepository> { SponsorListRepository(httpClient = get()) }

    viewModel<SponsorListViewModel> { SponsorListViewModel(repository = get()) }

    viewModel<SshSettingsViewModel> {
        SshSettingsViewModel(
            context = get(),
            linuxRuntime = get(),
            preferences = get(),
            manager = get(),
        )
    }

    viewModel<StorageUsageViewModel> {
        val pathManager = get<top.wkbin.taixu.runtime.RuntimePathManager>()
        StorageUsageViewModel(
            storageManager = get(),
            workspaceCleanupEngine = get(),
            workspaceNamesProvider = {
                val dirs = pathManager.workspaceDir.listFiles()
                    ?.filter { it.isDirectory && !it.name.startsWith(".") }
                    ?.map { it.name }
                    ?.sorted()
                    .orEmpty()
                listOf("default") + dirs
            },
            maintenancePreferences = get(),
            maintenanceScheduler = getOrNull(),
        )
    }

    viewModel<McpCatalogViewModel> {
        McpCatalogViewModel(
            mcpServerRepository = get(),
            toolManager = get(),
            updater = get(),
            remoteServers = get(),
            logger = get(),
        )
    }

    viewModel<ToolCenterViewModel> {
        ToolCenterViewModel(
            toolManager = get(),
            linuxRuntime = get(),
            firstUseGuidePreferences = get(),
            logger = get(),
            remoteServers = get(),
            mcpServerRepository = get(),
        )
    }

    viewModel<ToolDetailViewModel> {
        ToolDetailViewModel(
            toolManager = get(),
            settingsDataStore = get(),
            providerRepository = get(),
            aiModelDao = get(),
            toolSettingsRepository = get(),
            linuxRuntime = get(),
            logger = get(),
        )
    }

    single<StatsRepository> {
        StatsRepository(
            runtimeRepository = get(),
            sessionRepository = get(),
            aiModelRepository = get(),
            appStatsPreferences = get(),
            botRepository = getOrNull(),
            groupSessions = getOrNull(),
            assignments = getOrNull(),
        )
    }

    viewModel<StatsViewModel> { StatsViewModel(statsRepository = get()) }
}
