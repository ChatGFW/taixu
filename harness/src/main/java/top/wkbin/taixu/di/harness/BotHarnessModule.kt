package top.wkbin.taixu.di.harness

import org.koin.core.qualifier.named
import org.koin.dsl.module
import top.wkbin.taixu.core.database.repository.BotScheduleRepository
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.harness.ProviderClient
import top.wkbin.taixu.harness.approval.RunInitiator
import top.wkbin.taixu.harness.approval.RunInitiatorContext
import top.wkbin.taixu.harness.bot.BotAssignmentExecutor
import top.wkbin.taixu.harness.bot.BotAssignmentRuntime
import top.wkbin.taixu.harness.bot.BotAssignmentTracker
import top.wkbin.taixu.harness.bot.BotChiefProvisioner
import top.wkbin.taixu.harness.bot.BotCookieSlotManager
import top.wkbin.taixu.harness.bot.BotModelManager
import top.wkbin.taixu.harness.bot.BotOrchestrator
import top.wkbin.taixu.harness.bot.ExternalAgentRuntimeService
import top.wkbin.taixu.harness.bot.SecretManagerSlotCipher
import top.wkbin.taixu.harness.bot.GroupGovernanceGuard
import top.wkbin.taixu.harness.bot.GroupTaskUsage
import top.wkbin.taixu.harness.bot.TaskBudgetGuard
import top.wkbin.taixu.harness.bot.archive.BotPackageService
import top.wkbin.taixu.harness.bot.diagnostics.BotDiagnosticsExporter
import top.wkbin.taixu.harness.bot.market.BotMarketRepository
import top.wkbin.taixu.harness.bot.market.GroupTeamImporter
import top.wkbin.taixu.harness.bot.inbox.BotInboxProjection
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.bot.memory.BotMemoryModelResolver
import top.wkbin.taixu.harness.bot.memory.BotMemoryReviewService
import top.wkbin.taixu.harness.bot.memory.BotMemoryTurnObserver
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.bot.memory.ScopedBotMemoryCoordinator
import top.wkbin.taixu.harness.bot.schedule.BotScheduleRunner
import top.wkbin.taixu.harness.bot.schedule.BotScheduleWakeup
import top.wkbin.taixu.harness.bot.schedule.BotScheduledSubmission
import top.wkbin.taixu.harness.groupchat.BotAttachmentPreparer
import top.wkbin.taixu.harness.groupchat.GroupChatDispatcher
import top.wkbin.taixu.harness.groupchat.GroupContextScope
import top.wkbin.taixu.harness.groupchat.GroupReplyFreshness
import top.wkbin.taixu.harness.plugins.HarnessPlugin
import top.wkbin.taixu.harness.plugins.botManagementPlugin
import top.wkbin.taixu.harness.plugins.botMemoryPlugin
import top.wkbin.taixu.harness.plugins.botSchedulePlugin
import top.wkbin.taixu.harness.session.SessionControl

/** PersonaBot：独立会话、Git 记忆、群聊调度与定时唤醒。 */
val botHarnessModule = module {
    single { ExternalAgentRuntimeService(get(), get(), get()) }
    single { GroupGovernanceGuard(get(), get(), get()) }
    single { GroupTeamImporter(get(), get(), get()) }
    single { BotModelManager(get(), get(), get(), get(), get()) }
    single { GroupContextScope(groups = get(), assignments = get(), nativeTasks = get()) }
    single { GroupReplyFreshness(groups = get(), messages = get(), contextScope = get()) }
    single { BotMemoryManager(pathManager = get(), logger = get()) }
    single { ScopedBotMemoryCoordinator(memoryManager = get(), botRepository = get(), groupRepository = get()) }
    single {
        BotResidentMemory(
            memory = get(),
            scopedCoordinator = get(),
            botRepository = get(),
            secretRepository = getOrNull(),
            mcpServerRepository = getOrNull(),
        )
    }
    single<BotMemoryModelResolver> {
        BotMemoryModelResolver { modelId, variant ->
            runCatching { get<ProviderClient>().resolveConfigured(modelId, variant) }.getOrNull()
        }
    }
    single {
        BotMemoryReviewService(
            memoryManager = get(),
            scopedCoordinator = get(),
            caller = get(),
            modelResolver = get(),
            logger = get(),
            json = get(),
        )
    }
    single {
        BotMemoryTurnObserver(
            eventBus = get(),
            botRepository = get(),
            groupRepository = get(),
            sessionControl = get(),
            reviewService = get(),
            logger = get(),
        )
    }
    single { BotAttachmentPreparer(context = get(), paths = get()) }
    single { TaskBudgetGuard(get()) }
    single { BotAssignmentTracker(repository = get()) }
    single { GroupTaskUsage(assignments = get(), runtime = get(), budgets = get()) }
    single {
        BotCookieSlotManager(
            filesDir = get<android.content.Context>().filesDir,
            botRepository = get<PersonaBotRepository>(),
            assignmentRepository = getOrNull(),
            cipher = SecretManagerSlotCipher(get()),
        )
    }
    single {
        BotOrchestrator(
            botRepository = get<PersonaBotRepository>(),
            groupRepository = get<GroupChatRepository>(),
            groupSessionRepository = get(),
            sessionRepository = get(),
            sessionControl = get(),
            laneRunner = get(),
            memoryManager = get(),
            residentMemory = get(),
            logger = get(), assignmentRepository = get(),
            modelManager = get(),
            inboxRepository = get(),
            cookieSlotManager = getOrNull(),
        )
    }
    single {
        GroupChatDispatcher(
            groupRepository = get<GroupChatRepository>(),
            botRepository = get<PersonaBotRepository>(),
            attachmentPreparer = get(),
            orchestrator = get(),
            sessionControl = get(),
            logger = get(),
            freshness = get(),
            taskRepository = get(),
            runtimeRepository = get(),
            contextScope = get(),
            inbox = get(),
        )
    }
    single {
        BotAssignmentRuntime(
            repository = get(),
            groups = get(),
            bots = get(),
            sessions = get(),
            control = get(),
            tracker = get(),
            logger = get(),
            executor = get(),
            modelManager = get(),
            taskUsage = get(),
            nativeTasks = get(),
            runtimeRepository = get(),
            capabilityScope = get(),
            inbox = get(),
        )
    }
    single<BotAssignmentExecutor> {
        BotAssignmentExecutor { task, request, admitted ->
                val groups = get<GroupChatRepository>()
                val bots = get<PersonaBotRepository>()
                val group = requireNotNull(groups.getGroup(requireNotNull(task.groupId)))
                val target = requireNotNull(bots.getBot(task.botId))
                val caller = requireNotNull(bots.getBot(requireNotNull(task.reportToBotId)))
                val proposal = task.proposalId?.let { groups.getProposal(it) }
                val reviewContext = proposal?.let { "\n【绑定方案 ${it.id} v${task.proposalVersion} · ${it.decision}，成员材料】\n${it.content}\n审核依据：${it.reason}\n" }.orEmpty()
                get<GroupChatDispatcher>().runAssignment(
                    group, target, caller,
                    "【独立任务 ${task.id} · 第 ${task.revision} 轮】\n${request.instruction}\n$reviewContext" +
                            "这是同一任务的后续工作，先核验已有产物再修改。真正受阻时用 report-assignment 记录原因与产物；偏好问题60秒未回复采用推荐项继续。",
                    task.id, task.writePaths, task.sessionId, admitted
                )
        }
    }
    single<BotScheduledSubmission> {
        BotScheduledSubmission { bot, instruction, group, scheduleId ->
            kotlinx.coroutines.withContext(
                RunInitiatorContext(
                    RunInitiator.schedule(scheduleId),
                ),
            ) {
                get<GroupChatDispatcher>().triggerScheduled(bot, instruction, group)
            }
        }
    }
    single { BotInboxProjection(repository = get(), logger = get()) }
    single { BotScheduleRunner(scheduleRepository = get(), botRepository = get(), logger = get(), submit = get(), inbox = get()) }
    single { BotPackageService(botRepository = get<PersonaBotRepository>(), orchestrator = get(), memoryManager = get(), json = get(), logger = get()) }
    single {
        BotDiagnosticsExporter(
            groupRepository = get<GroupChatRepository>(),
            assignmentRepository = get(),
            groupSessionRepository = get(),
            sessionControl = get(),
            runtimeRepository = get(),
            json = get(),
            logger = get(),
            nativeTasks = get(),
        )
    }
    single { BotChiefProvisioner(botRepository = get(), orchestrator = get(), pathManager = get(), logger = get()) }
    single { BotMarketRepository(orchestrator = get(), subagentRepository = get()) }
    single<HarnessPlugin>(named("taixu.bot-memory")) { botMemoryPlugin(get<PersonaBotRepository>(), get(), get(), get()) }
    single<HarnessPlugin>(named("taixu.bot-management")) {
        botManagementPlugin(
            botRepository = get<PersonaBotRepository>(),
            groupRepository = get<GroupChatRepository>(),
            orchestrator = { get() },
            dispatcher = { get() },
            assignments = get(),
            logger = get(),
            runtime = { get() },
            modelManager = get(),
            sessionStates = { get<SessionControl>().sessionRunStates.value },
            todoRepository = get(),
            memoryManager = get(),
            capabilityScope = get(),
            mcpManager = get(),
            secretRepository = get(),
            inbox = get(),
        )
    }
    single<HarnessPlugin>(named("taixu.bot-schedule")) {
        botSchedulePlugin(
            botRepository = get<PersonaBotRepository>(),
            groupRepository = get<GroupChatRepository>(),
            scheduleRepository = get<BotScheduleRepository>(),
            wakeup = { getOrNull<BotScheduleWakeup>() },
            logger = get(),
        )
    }
}
