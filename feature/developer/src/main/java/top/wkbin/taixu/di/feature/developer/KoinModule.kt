package top.wkbin.taixu.di.feature.developer

import org.koin.dsl.module
import top.wkbin.taixu.ui.developer.DeveloperViewModel
import top.wkbin.taixu.ui.developer.RuntimeReliabilityViewModel
import top.wkbin.taixu.ui.developer.SessionDiagnosticsViewModel
import org.koin.core.module.dsl.viewModel

/** Dependency registrations owned by the feature:developer module. */
val featureDeveloperModule = module {
    viewModel<SessionDiagnosticsViewModel> {
        SessionDiagnosticsViewModel(feedback = get(), sessions = get(), approvalAudits = get())
    }
    viewModel<DeveloperViewModel> {
        DeveloperViewModel(
            linuxRuntime = get(),
            runtimeManager = get(),
            runtimePreferences = get(),
            agentPreferences = get(),
            registryPreferences = get(),
            onboardingPreferences = get(),
            toolRegistry = get(),
            toolManager = get(),
            logger = get(),
            embeddedAdbManager = get(),
        )
    }
    viewModel<RuntimeReliabilityViewModel> {
        RuntimeReliabilityViewModel(
            recoveryCoordinator = get(),
            safeModeTracker = get(),
            lkgStore = get(),
            snapshotArchive = get(),
            pathManager = get(),
            runtimePreferences = get(),
            mcpServers = getOrNull(),
        )
    }
}
