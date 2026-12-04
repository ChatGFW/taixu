package top.wkbin.taixu.di.feature.bot

import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import top.wkbin.taixu.core.database.repository.BotMemberGroupRepository
import top.wkbin.taixu.core.database.repository.BotScheduleRepository
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.harness.bot.ExternalAgentRuntimeService
import top.wkbin.taixu.harness.bot.schedule.BotScheduleWakeup
import top.wkbin.taixu.runtime.webchat.ExternalAgentRuntimeServer
import top.wkbin.taixu.ui.bot.BotBrowserTakeoverBus
import top.wkbin.taixu.ui.bot.BotConnectorController
import top.wkbin.taixu.ui.bot.BotDetailViewModel
import top.wkbin.taixu.ui.bot.BotDirectChatViewModel
import top.wkbin.taixu.ui.bot.BotListViewModel
import top.wkbin.taixu.ui.bot.BotUnifiedInboxController
import top.wkbin.taixu.ui.bot.GroupChatViewModel

/** Dependency registrations owned by the feature:bot module. */
val featureBotModule = module {
    single {
        BotBrowserTakeoverBus(
            browserRegistry = getOrNull(),
        )
    }
    single {
        BotConnectorController(
            botRepository = get<PersonaBotRepository>(),
            orchestrator = get(),
            secretRepository = getOrNull(),
            mcpServerRepository = getOrNull(),
            mcpOAuthCoordinator = getOrNull(),
            mcpOAuthCredentials = getOrNull(),
            residentMemory = getOrNull(),
            phoneSkillStore = getOrNull(),
            takeoverBus = get(),
        )
    }
    single {
        BotUnifiedInboxController(
            botRepository = get<PersonaBotRepository>(),
            approvals = get(),
            secrets = get(),
            assignments = get(),
            sessionControl = get(),
            inboxProjection = get(),
        )
    }
    viewModel<BotListViewModel> {
        BotListViewModel(
            context = get(),
            botRepository = get<PersonaBotRepository>(),
            groupRepository = get<GroupChatRepository>(),
            memberGroupRepository = get<BotMemberGroupRepository>(),
            scheduleRepository = get<BotScheduleRepository>(),
            orchestrator = get(),
            marketRepository = get(), teamImporter = get(),
            packageService = get(),
            models = get(),
            wakeup = getOrNull<BotScheduleWakeup>(),
            chiefProvisioner = getOrNull(),
            unifiedInbox = getOrNull(),
            sessionControl = getOrNull(),
        )
    }
    viewModel<BotDetailViewModel> {
        BotDetailViewModel(
            context = get(),
            botRepository = get<PersonaBotRepository>(),
            groupRepository = get<GroupChatRepository>(),
            scheduleRepository = get<BotScheduleRepository>(),
            orchestrator = get(),
            memoryManager = get(),
            models = get(),
            packageService = get(),
            wakeup = getOrNull<BotScheduleWakeup>(),
            mcpServerRepository = getOrNull(),
            externalRuntime = getOrNull<ExternalAgentRuntimeService>(),
            externalRuntimeServer = getOrNull<ExternalAgentRuntimeServer>(),
            secretRepository = getOrNull(),
            scopedMemory = getOrNull(),
        )
    }
    viewModel<GroupChatViewModel> {
        GroupChatViewModel(
            context = get(),
            groupRepository = get<GroupChatRepository>(),
            botRepository = get<PersonaBotRepository>(),
            dispatcher = get(),
            exporter = get(),
            groupSessions = get(),
            approvals = get(),
            sessionControl = get(),
            assignments = get(), assignmentRuntime = get(),
            orchestrator = get(),
            scheduleRepository = get<BotScheduleRepository>(), budgets = get(), memberGroups = get(),
            scopedMemory = getOrNull(),
            todoRepository = getOrNull(),
            memoryManager = getOrNull(),
            secretRepository = getOrNull(),
        )
    }
    viewModel<BotDirectChatViewModel> {
        BotDirectChatViewModel(
            botRepository = get<PersonaBotRepository>(),
            orchestrator = get(),
            sessionControl = get(),
            approvals = get(),
            scopedMemory = getOrNull(),
            attachmentPreparer = getOrNull(),
            sessionRepository = getOrNull(),
        )
    }
}
