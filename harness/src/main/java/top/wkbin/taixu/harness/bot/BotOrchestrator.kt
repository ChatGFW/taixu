package top.wkbin.taixu.harness.bot

import kotlinx.coroutines.flow.first

import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.core.database.repository.BotGroupSessionRepository
import top.wkbin.taixu.core.database.repository.BotInboxRepository
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.harness.bot.memory.BotMemoryManager
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.session.PromptSubmission
import top.wkbin.taixu.harness.session.SessionControl
import top.wkbin.taixu.harness.subagent.SubagentLaneResult
import top.wkbin.taixu.harness.subagent.SubagentLaneRunner
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.wkbin.taixu.core.database.repository.BotAssignmentRepository
import top.wkbin.taixu.core.model.bot.BotCapabilityPolicy
import top.wkbin.taixu.harness.effects.safeTake

/**
 * PersonaBot 生命周期编排：独占会话、模型选择、人格记忆与后台 Lane 委派。
 *
 * 新建会话采用 FULL_ACCESS；已有会话保留执行目标，群聊通过审批面板恢复等待的操作。
 * Bot 生命周期操作另有主控 Bot 身份校验（见 BotManagementPlugin）。
 */
class BotOrchestrator(
    private val botRepository: PersonaBotRepository,
    private val groupRepository: GroupChatRepository,
    private val groupSessionRepository: BotGroupSessionRepository,
    private val sessionRepository: HarnessSessionRepository,
    private val sessionControl: SessionControl,
    private val laneRunner: SubagentLaneRunner,
    private val memoryManager: BotMemoryManager,
    private val residentMemory: BotResidentMemory,
    private val logger: AppLogger,
    private val modelManager: BotModelManager,
    private val assignmentRepository: BotAssignmentRepository? = null,
    private val inboxRepository: BotInboxRepository? = null,
    private val cookieSlotManager: BotCookieSlotManager? = null,
) {
    private val groupSessionLocks = ConcurrentHashMap<String, Mutex>()
    private val directSessions = BotDirectSessionSupport(
        botRepository, sessionRepository, sessionControl, residentMemory, logger, modelManager,
    )

    suspend fun createBot(
        name: String,
        role: String,
        systemPrompt: String,
        modelId: String? = null,
        isMainBot: Boolean = false,
        colorHex: String = "#3D5AFE",
        groupId: String? = null,
        avatarSeed: String? = null,
        modelVariant: String? = null,
        allowModelSelection: Boolean = false,
        isPrivate: Boolean = false,
        workspacePath: String? = null,
        approvalMode: String? = null,
    ): Bot {
        val cleanName = name.trim().safeTake(40)
        val cleanRole = role.trim().safeTake(40)
        require(cleanName.isNotBlank()) { "Bot 名称不能为空" }
        require(cleanRole.isNotBlank()) { "Bot 职责不能为空" }
        require(systemPrompt.isNotBlank()) { "Bot 人格设定不能为空" }
        val selection = modelManager.validate(modelId, modelVariant)

        val existing = botRepository.listBots()
        val main = if (isPrivate) false else (isMainBot || existing.none { it.isMainBot })
        BotPrivacyPolicy.validateConstraints(isPrivate, isMainBot, groupId != null)
        val botId = UUID.randomUUID().toString()
        val resolvedWorkspace = BotPrivacyPolicy.normalizeWorkspace(workspacePath, botId, isPrivate)
        val sessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val bot = Bot(
            id = botId,
            name = cleanName,
            role = cleanRole,
            systemPrompt = systemPrompt.trim(),
            avatarSeed = avatarSeed?.takeIf { it.isNotBlank() } ?: cleanName,
            modelId = selection.first,
            modelVariant = selection.second,
            allowModelSelection = allowModelSelection,
            providerId = null,
            sessionId = sessionId,
            isMainBot = main,
            colorHex = colorHex,
            createdAt = now,
            updatedAt = now,
            isPrivate = isPrivate,
            workspacePath = resolvedWorkspace,
            approvalMode = approvalMode?.takeIf { it.isNotBlank() },
        )

        try {
            sessionRepository.upsert(sessionEntity(bot, now))
            memoryManager.initRepo(botId, cleanName)
            memoryManager.writeMemory(botId, BotMemoryManager.PERSONA, bot.systemPrompt, "feat: 写入初始 Persona")
            botRepository.saveBot(bot)
            botRepository.recordDirectSession(botId, sessionId, now)
            if (groupId != null) {
                val order = groupRepository.getMembers(groupId).size
                groupRepository.addMember(groupId, botId, order)
            }
            logger.i("[BotOrchestrator] 已孵化 Bot: $cleanName ($botId), session=$sessionId")
            return bot
        } catch (failure: Throwable) {
            runCatching { botRepository.deleteBot(botId) }
            runCatching { sessionRepository.deleteSession(sessionId) }
            runCatching { memoryManager.deleteMemory(botId) }
            throw failure
        }
    }

    suspend fun updateBot(
        botId: String,
        name: String,
        role: String,
        systemPrompt: String,
        modelId: String?,
        isMainBot: Boolean,
        avatarSeed: String? = null,
        modelVariant: String? = null,
        allowModelSelection: Boolean? = null,
        capabilityServerNames: List<String>? = null,
        capabilityPolicy: BotCapabilityPolicy? = null,
        isPrivate: Boolean? = null,
        workspacePath: String? = currentWorkspaceSentinel,
        approvalMode: String? = currentWorkspaceSentinel,
    ): Bot = modelManager.withBotLock(botId) {
        val current = requireNotNull(botRepository.getBot(botId)) { "Bot 不存在" }
        val selection = modelManager.validate(modelId, modelVariant)
        val cleanName = name.trim().safeTake(40).ifBlank { current.name }
        val cleanRole = role.trim().safeTake(40).ifBlank { current.role }
        val nextPrivate = isPrivate ?: current.isPrivate
        val keepMain = if (!isMainBot && current.isMainBot) {
            !botRepository.listBots().any { it.id != botId && it.isMainBot }
        } else {
            isMainBot
        }
        val inGroups = if (nextPrivate) groupRepository.observeGroupsForBot(botId).first().isNotEmpty() else false
        BotPrivacyPolicy.validateConstraints(nextPrivate, keepMain, inGroups)
        val nextWorkspace = if (workspacePath === currentWorkspaceSentinel) {
            if (nextPrivate && current.workspacePath.isNullOrBlank()) BotPrivacyPolicy.defaultPrivateWorkspace(botId) else current.workspacePath
        } else {
            BotPrivacyPolicy.normalizeWorkspace(workspacePath, botId, nextPrivate)
        }
        val nextApproval = if (approvalMode === currentWorkspaceSentinel) current.approvalMode else approvalMode?.takeIf { it.isNotBlank() }
        val updated = current.copy(
            name = cleanName,
            role = cleanRole,
            systemPrompt = systemPrompt.trim().ifBlank { current.systemPrompt },
            modelId = selection.first,
            modelVariant = selection.second,
            allowModelSelection = allowModelSelection ?: current.allowModelSelection,
            isMainBot = keepMain,
            avatarSeed = avatarSeed?.takeIf { it.isNotBlank() } ?: current.avatarSeed,
            capabilityServerNames = if (capabilityPolicy != null) capabilityPolicy.servers else capabilityServerNames ?: current.capabilityServerNames,
            capabilityToolNames = capabilityPolicy?.tools ?: current.capabilityToolNames,
            capabilityExpiresAt = if (capabilityPolicy != null) capabilityPolicy.expiresAt else current.capabilityExpiresAt,
            capabilityCatalogNames = capabilityPolicy?.catalogServers ?: current.capabilityCatalogNames,
            isPrivate = nextPrivate,
            workspacePath = nextWorkspace,
            approvalMode = nextApproval,
            updatedAt = System.currentTimeMillis(),
        )
        botRepository.saveBot(updated)
        if (current.workspacePath != null && updated.workspacePath == null) {
            sessionRepository.findById(updated.sessionId)?.takeIf { it.workspace == current.workspacePath }?.let {
                sessionRepository.upsert(it.copy(workspace = "", updatedAt = updated.updatedAt))
            }
        }
        ensureSessionRow(updated, updated.sessionId, sessionTitle(updated), updated.approvalMode ?: ApprovalMode.FULL_ACCESS.id)
        sessionRepository.rename(updated.sessionId, sessionTitle(updated), updated.updatedAt)
        modelManager.syncSessions(updated)
        if (updated.systemPrompt != current.systemPrompt) {
            memoryManager.writeMemory(botId, BotMemoryManager.PERSONA, updated.systemPrompt, "feat: 更新 Persona 设定")
            // 用户改人格是显式动作：让所有会话下一轮立即读到新版本；模型自己的 memory-write 不刷新。
            residentMemory.invalidateBot(botId)
        }
        updated
    }

    suspend fun saveMemoryDocument(botId: String, path: String, content: String, expectedRevision: String?) {
        memoryManager.writeMemory(botId, path, content, "memory: 编辑 $path", expectedRevision)
        residentMemory.invalidateBot(botId)
    }

    suspend fun rollbackMemory(botId: String, hash: String) =
        memoryManager.rollbackToCommit(botId, hash).also { residentMemory.invalidateBot(botId) }

    suspend fun deleteBot(botId: String) = deleteBotInternal(botId, allowMainBot = false)

    /** 仅用于首次导入中途失败的回滚清理，允许清理刚生成的半成品主控 Bot。 */
    internal suspend fun deleteBotForRollback(botId: String) = deleteBotInternal(botId, allowMainBot = true)

    private suspend fun deleteBotInternal(botId: String, allowMainBot: Boolean) {
        val bot = botRepository.getBot(botId) ?: return
        val adminGroups = groupRepository.countGroupsAsAdmin(botId)
        check(adminGroups == 0) { "该 Bot 仍是 $adminGroups 个群聊的管理员，请先转移管理员" }
        if (!allowMainBot) check(!bot.isMainBot) { "主控 Bot 不能直接删除，请先把主控角色移交给其他 Bot" }
        assignmentRepository?.assignmentsForBot(botId)?.forEach { task ->
            assignmentRepository.cancelAssignment(task.id)
            task.sessionId?.let { sessionControl.deleteSession(it) }
        }
        (botRepository.listDirectSessionIds(botId) + bot.sessionId).distinct().forEach { sessionId ->
            runCatching { sessionControl.deleteSession(sessionId) }
                .onFailure { logger.w("[BotOrchestrator] 删除 Bot 会话失败: ${it.message}", it) }
        }
        runCatching { groupSessionRepository.listSessionIdsForBot(botId) }.getOrDefault(emptyList())
            .forEach { sessionId ->
                runCatching { sessionControl.deleteSession(sessionId) }
                    .onFailure { logger.w("[BotOrchestrator] 删除群维度会话失败: ${it.message}", it) }
            }
        botRepository.deleteBot(botId)
        inboxRepository?.deleteForBot(botId)
        cookieSlotManager?.deleteBotSlot(botId)
        residentMemory.invalidateBot(botId)
        memoryManager.deleteMemory(botId)
        logger.i("[BotOrchestrator] 已删除 Bot: ${bot.name}")
    }

    /** 主控角色移交（仅用户可调用）：先撤销现有主控再提升目标，会话与人格不受影响。 */
    suspend fun setMainBot(botId: String): Bot = modelManager.withBotLock(botId) {
        val target = requireNotNull(botRepository.getBot(botId)) { "Bot 不存在" }
        require(!target.isPrivate) { "隐私 Bot 不能设为主控，请先关闭隐私隔离" }
        val now = System.currentTimeMillis()
        botRepository.listBots().filter { it.isMainBot && it.id != botId }.forEach { current ->
            botRepository.saveBot(current.copy(isMainBot = false, updatedAt = now))
        }
        val promoted = target.copy(isMainBot = true, updatedAt = now)
        botRepository.saveBot(promoted)
        logger.i("[BotOrchestrator] 主控已移交: ${promoted.name}")
        promoted
    }

    /** 独占会话可能被用户在会话列表里删除；发言前自愈，避免 SESSION_NOT_FOUND。 */
    suspend fun ensureSession(bot: Bot) = modelManager.withBotLock(bot.id) {
        val current = requireNotNull(botRepository.getBot(bot.id)) { "Bot 不存在" }
        ensureSessionRow(current, current.sessionId, sessionTitle(current), current.approvalMode ?: ApprovalMode.FULL_ACCESS.id)
        botRepository.recordDirectSession(current.id, current.sessionId, current.updatedAt)
    }

    suspend fun createDirectSession(botId: String, title: String? = null): String = directSessions.create(botId, title)
    suspend fun switchDirectSession(botId: String, sessionId: String) = directSessions.switch(botId, sessionId)
    suspend fun deleteDirectSession(botId: String, sessionId: String): String = directSessions.delete(botId, sessionId)

    /**
     * 群维度会话：同一 Bot 在不同群使用独立 Harness 会话，历史、上下文与 Lane 互不污染。
     * 映射缺失时按需创建；同一 (bot, group) 只会创建一次。
     */
    suspend fun ensureGroupSession(bot: Bot, groupId: String): String = modelManager.withBotLock(bot.id) {
        ensureGroupSessionLocked(requireNotNull(botRepository.getBot(bot.id)) { "Bot 不存在" }, groupId)
    }

    private suspend fun ensureGroupSessionLocked(bot: Bot, groupId: String): String =
        groupSessionLocks.computeIfAbsent("${bot.id}:$groupId") { Mutex() }.withLock {
        val existing = groupSessionRepository.sessionIdFor(bot.id, groupId)
        val group = groupRepository.getGroup(groupId)
        val title = groupSessionTitle(bot, group?.name)
        // 群统一审批模式（DS Bot"全员统一沙盒预设"）：群维度会话创建与自愈都对齐该模式，
        // 覆盖成员个人会话的默认权限；null = 沿用完全访问。
        val approvalMode = group?.unifiedApprovalMode?.takeIf { it.isNotBlank() }
            ?: ApprovalMode.FULL_ACCESS.id
        if (existing != null && sessionRepository.findById(existing) != null) {
            ensureSessionRow(bot, existing, title, approvalMode)
            return@withLock existing
        }
        // 修复旧版本留下的悬空映射；重建必须使用新 ID，不能重新匹配旧诊断日志。
        if (existing != null) sessionControl.deleteSession(existing)
        val sessionId = UUID.randomUUID().toString()
        sessionRepository.upsert(sessionEntity(bot, System.currentTimeMillis(), sessionId, title, approvalMode))
        groupSessionRepository.save(bot.id, groupId, sessionId)
        logger.i("[BotOrchestrator] 创建群维度 Bot 会话: ${bot.name} @ $groupId ($sessionId)")
        sessionId
    }

    suspend fun groupSessionId(botId: String, groupId: String): String? =
        groupSessionRepository.sessionIdFor(botId, groupId)

    suspend fun groupIdForSession(sessionId: String): String? =
        groupSessionRepository.groupIdForSession(sessionId)

    /** 解散群聊前移除各 Bot 的群维度会话，避免留下无主会话。 */
    suspend fun deleteGroupSessions(groupId: String) {
        val independent = assignmentRepository?.observeForGroup(groupId)?.first().orEmpty()
            .filter { it.independent }.mapNotNull { it.sessionId }
        (groupSessionRepository.listSessionIdsForGroup(groupId) + independent).distinct().forEach { sessionId ->
            sessionControl.deleteSession(sessionId)
            residentMemory.invalidateSession(sessionId)
        }
    }

    private suspend fun ensureSessionRow(
        bot: Bot,
        sessionId: String,
        title: String,
        approvalMode: String = ApprovalMode.FULL_ACCESS.id,
    ) {
        val existing = sessionRepository.findById(sessionId)
        if (existing == null) {
            sessionRepository.upsert(
                sessionEntity(bot, System.currentTimeMillis(), sessionId, title, approvalMode),
            )
            logger.w("[BotOrchestrator] Bot 会话缺失，已重建: ${bot.name} ($sessionId)")
            return
        }
        val now = System.currentTimeMillis()
        // Bot 私聊会话保持完全访问（自动执行没有审批 UI）；群维度会话按群统一审批模式对齐，
        // 有统一模式的群把旧会话收敛到该模式，没有的沿用完全访问。
        val targetWorkspace = if (sessionId == bot.sessionId) {
            bot.workspacePath ?: existing.workspace
        } else {
            existing.workspace
        }
        if (existing.approvalMode != approvalMode || existing.workspace != targetWorkspace) {
            sessionRepository.upsert(
                existing.copy(
                    approvalMode = approvalMode,
                    workspace = targetWorkspace,
                    updatedAt = now,
                ),
            )
            logger.i("[BotOrchestrator] Bot 会话配置已对齐: ${bot.name} ($approvalMode)")
        }
        if (existing.modelId != bot.modelId || existing.modelVariant != bot.modelVariant) {
            sessionRepository.setModelSelection(sessionId, bot.modelId, bot.modelVariant, now)
        }
    }

    suspend fun sendMessageToBot(botId: String, text: String, imageUrls: List<String> = emptyList()): PromptSubmission {
        val bot = requireNotNull(botRepository.getBot(botId)) { "Bot $botId 不存在" }
        ensureSession(bot)
        return sessionControl.submit(bot.sessionId, text, imageUrls)
    }

    suspend fun dispatchSubtask(
        botId: String,
        taskPrompt: String,
        writePaths: List<String> = emptyList(),
        extraContext: String = "",
        laneName: String? = null,
        groupId: String? = null,
    ): SubagentLaneResult {
        val bot = requireNotNull(botRepository.getBot(botId)) { "Bot $botId 未就绪" }
        val sessionId = if (groupId != null) {
            ensureGroupSession(bot, groupId)
        } else {
            ensureSession(bot)
            bot.sessionId
        }
        val memoryContext = residentMemory.render(botId, sessionId)
        val prompt = buildString {
            if (memoryContext.isNotBlank()) appendLine(memoryContext).appendLine()
            if (extraContext.isNotBlank()) appendLine(extraContext).appendLine()
            appendLine("【当前指派的专项工作】")
            appendLine(taskPrompt)
        }
        val workspace = sessionRepository.findById(sessionId)?.workspace.orEmpty()
        val resolvedLaneName = laneName
            ?: "subagent:bot-${bot.id.take(8)}:${UUID.randomUUID().toString().take(8)}"
        return laneRunner.run(
            sessionId = sessionId,
            laneName = resolvedLaneName,
            prompt = prompt,
            workspace = workspace,
            modelId = bot.modelId,
            modelVariant = bot.modelVariant,
            writePaths = writePaths,
        )
    }

    suspend fun findBotBySession(sessionId: String): Bot? = botRepository.getBotBySessionId(sessionId)

    private fun sessionTitle(bot: Bot): String = BotDirectSessionSupport.defaultTitle(bot)

    private fun groupSessionTitle(bot: Bot, groupName: String?): String =
        "${BotDirectSessionSupport.defaultTitle(bot)} · ${groupName ?: "群聊"}"

    private fun sessionEntity(
        bot: Bot,
        now: Long,
        sessionId: String = bot.sessionId,
        title: String = sessionTitle(bot),
        approvalMode: String = bot.approvalMode ?: ApprovalMode.FULL_ACCESS.id,
    ) = BotDirectSessionSupport.buildSessionEntity(bot, sessionId, title, now, approvalMode)

    private companion object {
        val currentWorkspaceSentinel = String(charArrayOf('\u0000'))
    }
}
