package top.wkbin.taixu.harness.bot

import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.harness.bot.memory.BotResidentMemory
import top.wkbin.taixu.harness.session.SessionControl
import java.util.UUID

/**
 * Bot 私聊多会话生命周期支持：新建、切换与删除独立私聊会话，保持 [Bot.sessionId] 指向当前活跃会话。
 */
internal class BotDirectSessionSupport(
    private val botRepository: PersonaBotRepository,
    private val sessionRepository: HarnessSessionRepository,
    private val sessionControl: SessionControl,
    private val residentMemory: BotResidentMemory,
    private val logger: AppLogger,
    private val modelManager: BotModelManager,
) {
    suspend fun create(botId: String, title: String? = null): String = modelManager.withBotLock(botId) {
        val current = requireNotNull(botRepository.getBot(botId)) { "Bot 不存在" }
        val now = System.currentTimeMillis()
        // 兼容老数据：首次分叉多会话前确保当前活跃会话也登记在映射表里。
        botRepository.recordDirectSession(current.id, current.sessionId, current.updatedAt)
        val newSessionId = UUID.randomUUID().toString()
        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle(current)
        sessionRepository.upsert(buildSessionEntity(current, newSessionId, resolvedTitle, now))
        botRepository.recordDirectSession(current.id, newSessionId, now)
        botRepository.saveBot(current.copy(sessionId = newSessionId, updatedAt = now))
        logger.i("[BotOrchestrator] 新建 Bot 私聊会话: ${current.name} ($newSessionId)")
        newSessionId
    }

    suspend fun switch(botId: String, sessionId: String) = modelManager.withBotLock(botId) {
        val current = requireNotNull(botRepository.getBot(botId)) { "Bot 不存在" }
        val now = System.currentTimeMillis()
        if (sessionRepository.findById(sessionId) == null) {
            sessionRepository.upsert(buildSessionEntity(current, sessionId, defaultTitle(current), now))
        }
        botRepository.recordDirectSession(current.id, sessionId, now)
        if (current.sessionId != sessionId) {
            botRepository.saveBot(current.copy(sessionId = sessionId, updatedAt = now))
        }
        logger.i("[BotOrchestrator] 切换 Bot 私聊会话: ${current.name} -> $sessionId")
    }

    suspend fun delete(botId: String, sessionId: String): String = modelManager.withBotLock(botId) {
        val current = requireNotNull(botRepository.getBot(botId)) { "Bot 不存在" }
        val now = System.currentTimeMillis()
        botRepository.removeDirectSession(sessionId)
        runCatching { sessionControl.deleteSession(sessionId) }
            .onFailure { logger.w("[BotOrchestrator] 删除私聊会话失败: ${it.message}", it) }
        residentMemory.invalidateSession(sessionId)
        if (current.sessionId != sessionId) return@withBotLock current.sessionId

        val fallbackId = botRepository.listDirectSessionIds(botId)
            .firstOrNull { it != sessionId && sessionRepository.findById(it) != null }
            ?: UUID.randomUUID().toString().also { freshId ->
                sessionRepository.upsert(buildSessionEntity(current, freshId, defaultTitle(current), now))
                botRepository.recordDirectSession(current.id, freshId, now)
            }
        botRepository.saveBot(current.copy(sessionId = fallbackId, updatedAt = now))
        logger.i("[BotOrchestrator] 删除活跃私聊会话并切换至: ${current.name} -> $fallbackId")
        fallbackId
    }

    companion object {
        fun defaultTitle(bot: Bot): String = "🤖 ${bot.name}（${bot.role}）"

        fun buildSessionEntity(
            bot: Bot,
            sessionId: String = bot.sessionId,
            title: String = defaultTitle(bot),
            now: Long = System.currentTimeMillis(),
            approvalMode: String = bot.approvalMode ?: ApprovalMode.FULL_ACCESS.id,
        ) = HarnessSessionEntity(
            id = sessionId,
            title = title,
            createdAt = now,
            updatedAt = now,
            modelId = bot.modelId,
            modelVariant = bot.modelVariant,
            workspace = if (sessionId == bot.sessionId) bot.workspacePath.orEmpty() else "",
            projectType = "",
            approvalMode = approvalMode,
            executionTargetJson = "unbound",
        )
    }
}
