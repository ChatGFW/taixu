package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import top.wkbin.taixu.core.database.AgentApprovalRepository
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.database.repository.BotAssignmentRepository
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAssignmentStatus
import top.wkbin.taixu.core.model.bot.BotInboxSource
import top.wkbin.taixu.core.model.bot.BotSecretMeta
import top.wkbin.taixu.harness.bot.inbox.BotInboxProjection
import top.wkbin.taixu.harness.session.SessionControl

@Immutable
data class BotPendingApprovalItem(
    val request: AgentApprovalRequestEntity,
    val botId: String?,
    val botName: String,
    val groupId: String?,
    val groupName: String?,
)

@Immutable
data class BotUnifiedInboxState(
    val approvals: List<BotPendingApprovalItem> = emptyList(),
    val secretRequests: List<BotSecretMeta> = emptyList(),
    val blockedAssignments: List<BotAssignment> = emptyList(),
) {
    val totalCount: Int get() = approvals.size + secretRequests.size + blockedAssignments.size
}

/**
 * 借鉴 DS-Bot 的全局「待你处理」（Unified Inbox）控制器：
 * 聚合跨所有 Bot 私聊、群维度会话及独立任务的待审批/提问卡、`request-secret` 待填密钥卡与受阻任务，
 * 同时打通私聊会话的工具审批闭环（偿还让步总账 C2）。
 */
class BotUnifiedInboxController(
    private val botRepository: PersonaBotRepository,
    private val approvals: AgentApprovalRepository,
    private val secrets: BotSecretRepository,
    private val assignments: BotAssignmentRepository,
    private val sessionControl: SessionControl,
    private val inboxProjection: BotInboxProjection,
) {
    val state: Flow<BotUnifiedInboxState> = combine(
        botRepository.observeBots(),
        botRepository.observeBotSessionIds(),
        botRepository.observeGroupSessionRefs(),
        approvals.allPending,
        secrets.observePendingRequests(),
    ) { bots, botSessionIds, groupRefs, pendingApprovals, pendingSecrets ->
        val botById = bots.associateBy { it.id }
        val botByPrivateSession = bots.associateBy { it.sessionId }
        val mappedApprovals = pendingApprovals
            .filter { it.sessionId in botSessionIds }
            .map { req ->
                val groupRef = groupRefs[req.sessionId]
                val privateOwner = botByPrivateSession[req.sessionId]
                val ownerName = privateOwner?.name
                    ?: groupRef?.let { "群聊 · ${it.groupName}" }
                    ?: "独立任务会话"
                BotPendingApprovalItem(
                    request = req,
                    botId = privateOwner?.id,
                    botName = ownerName,
                    groupId = groupRef?.groupId,
                    groupName = groupRef?.groupName,
                )
            }
        val recentTasks = runCatching { assignments.listRecent(30) }.getOrDefault(emptyList())
            .filter { it.status == BotAssignmentStatus.BLOCKED || it.status == BotAssignmentStatus.INTERRUPTED }
            .map { task ->
                val resolvedName = botById[task.botId]?.name ?: task.botName
                task.copy(botName = resolvedName)
            }
        BotUnifiedInboxState(
            approvals = mappedApprovals,
            secretRequests = pendingSecrets,
            blockedAssignments = recentTasks,
        )
    }

    fun resolveApproval(requestId: String, approved: Boolean) {
        sessionControl.resolveApproval(requestId, approved)
    }

    fun answerQuestion(requestId: String, answersJson: String) {
        sessionControl.resolveQuestion(requestId, answersJson)
    }

    suspend fun fulfillSecretRequest(
        meta: BotSecretMeta,
        rawValue: String,
        onlyThisBot: Boolean,
    ) {
        val targetScope = if (onlyThisBot) meta.requestedByBotId ?: meta.scopeBotId else null
        secrets.saveSecretValue(
            name = meta.name,
            rawValue = rawValue,
            purpose = meta.purpose,
            scopeBotId = targetScope,
        )
        meta.requestedByBotId?.let { requester ->
            inboxProjection.handle(requester, BotInboxSource.SECRET_REQUEST, meta.name)
        }
    }

    suspend fun dismissSecretRequest(name: String) {
        secrets.deleteSecret(name)
    }
}
