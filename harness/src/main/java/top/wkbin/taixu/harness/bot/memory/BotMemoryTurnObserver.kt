package top.wkbin.taixu.harness.bot.memory

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.database.repository.GroupChatRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.events.HarnessEvent
import top.wkbin.taixu.harness.events.HarnessEventBus
import top.wkbin.taixu.harness.effects.safeTake
import top.wkbin.taixu.harness.session.SessionControl

/**
 * 订阅 [HarnessEventBus] 的主回合完成事件，在后台非阻塞触发 [BotMemoryReviewService]：
 * - Bot 私聊回合完成 → 自动审阅并提炼至个人 `preferences.md`；
 * - 群聊成员回合完成 → 按该群最新用户消息序号去重，每轮用户提问最多自动提炼一次至本群 `MEMORY.md`。
 */
class BotMemoryTurnObserver(
    private val eventBus: HarnessEventBus,
    private val botRepository: PersonaBotRepository,
    private val groupRepository: GroupChatRepository,
    private val sessionControl: SessionControl,
    private val reviewService: BotMemoryReviewService,
    private val logger: AppLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reviewedGroupSeq = ConcurrentHashMap<String, Long>()
    private val reviewedPrivateMsgId = ConcurrentHashMap<String, String>()

    private val started = AtomicBoolean(false)

    @Volatile
    var autoReviewEnabled: Boolean = true

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            eventBus.events.collect { event ->
                if (autoReviewEnabled && event is HarnessEvent.OperationFinished) {
                    if (event.laneName == "main" && event.outcome.equals("completed", ignoreCase = true)) {
                        runCatching { handleCompletedTurn(event.sessionId) }
                            .onFailure { logger.w("[BotMemoryTurnObserver] 自动记忆审阅异常: ${it.message}") }
                    }
                }
            }
        }
    }

    internal suspend fun handleCompletedTurn(sessionId: String) {
        val bot = botRepository.getBotBySessionId(sessionId) ?: return
        if (bot.sessionId == sessionId) {
            reviewPrivateTurn(bot, sessionId)
            return
        }
        val groupRef = botRepository.observeGroupSessionRefs().first()[sessionId] ?: return
        reviewGroupTurn(groupRef.groupId, groupRef.groupName, bot)
    }

    private suspend fun reviewPrivateTurn(bot: top.wkbin.taixu.core.model.bot.Bot, sessionId: String) {
        val history = runCatching { sessionControl.prepareRemoteSession(sessionId) }.getOrDefault(emptyList())
        val lastUser = history.lastOrNull { it is UserMessage } as? UserMessage ?: return
        val lastReply = history.lastOrNull { it is AssistantText } as? AssistantText ?: return
        if (reviewedPrivateMsgId.put(bot.id, lastUser.id) == lastUser.id) return
        reviewService.reviewBotTurn(bot, lastUser.text, lastReply.text)
    }

    private suspend fun reviewGroupTurn(
        groupId: String,
        groupName: String,
        speaker: top.wkbin.taixu.core.model.bot.Bot,
    ) {
        val messages = groupRepository.observeMessages(groupId).first()
        val lastUser = messages.lastOrNull { it.senderType == GroupSenderType.USER } ?: return
        val botReplies = messages.filter {
            it.seq > lastUser.seq && it.senderType == GroupSenderType.BOT && !it.isStreaming && it.content.isNotBlank()
        }
        if (botReplies.isEmpty()) return
        val previousSeq = reviewedGroupSeq.put(groupId, lastUser.seq)
        if (previousSeq == lastUser.seq) return
        val group = groupRepository.getGroup(groupId)
        val reviewer = group?.adminBotId?.let { botRepository.getBot(it) } ?: speaker
        val summary = botReplies.takeLast(3).joinToString("\n") { "${it.senderName}: ${it.content.safeTake(500)}" }
        reviewService.reviewGroupRound(groupId, groupName, reviewer, lastUser.content, summary)
    }
}
