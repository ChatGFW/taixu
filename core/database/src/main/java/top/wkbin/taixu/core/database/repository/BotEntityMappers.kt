package top.wkbin.taixu.core.database.repository

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.database.BotEntity
import top.wkbin.taixu.core.database.BotScheduleEntity
import top.wkbin.taixu.core.database.GroupMessageEntity
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotRuntimeMode
import top.wkbin.taixu.core.model.bot.BotSchedule
import top.wkbin.taixu.core.model.bot.GroupAttachment
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupReaction
import top.wkbin.taixu.core.model.bot.GroupSenderType
import top.wkbin.taixu.core.model.bot.GroupToolStep

internal fun BotEntity.toModel() = Bot(
    id = id,
    name = name,
    role = role,
    systemPrompt = systemPrompt,
    avatarSeed = avatarSeed,
    modelId = modelId,
    modelVariant = modelVariant,
    allowModelSelection = allowModelSelection,
    providerId = providerId,
    sessionId = sessionId,
    isMainBot = isMainBot,
    colorHex = colorHex,
    createdAt = createdAt,
    updatedAt = updatedAt,
    capabilityServerNames = decodeCapabilityServers(capabilityServerNames),
    capabilityToolNames = decodeCapabilityTools(capabilityServerNames),
    capabilityExpiresAt = decodeCapabilityExpiry(capabilityServerNames),
    capabilityCatalogNames = decodeCapabilityCatalog(capabilityServerNames),
    runtimeMode = BotRuntimeMode.parse(runtimeMode),
    isPrivate = isPrivate,
    workspacePath = workspacePath,
    approvalMode = approvalMode,
)

internal fun Bot.toEntity() = BotEntity(
    id = id,
    name = name,
    role = role,
    systemPrompt = systemPrompt,
    avatarSeed = avatarSeed,
    modelId = modelId,
    modelVariant = modelVariant,
    allowModelSelection = allowModelSelection,
    providerId = providerId,
    sessionId = sessionId,
    isMainBot = isMainBot,
    colorHex = colorHex,
    createdAt = createdAt,
    updatedAt = updatedAt,
    capabilityServerNames = encodeCapabilityServers(
        names = capabilityServerNames,
        tools = capabilityToolNames,
        expiresAt = capabilityExpiresAt,
        catalog = capabilityCatalogNames,
    ),
    runtimeMode = runtimeMode.name,
    isPrivate = isPrivate,
    workspacePath = workspacePath,
    approvalMode = approvalMode,
)

internal fun GroupMessageEntity.toModel(json: Json) = GroupMessage(
    id = id,
    groupId = groupId,
    senderId = senderId,
    senderName = senderName,
    senderType = runCatching { GroupSenderType.valueOf(senderType) }.getOrDefault(GroupSenderType.SYSTEM),
    content = content,
    timestamp = timestamp,
    isStreaming = isStreaming,
    delegatedTaskId = delegatedTaskId,
    attachments = json.decodeAttachments(attachmentsJson),
    reactions = json.decodeReactions(reactionsJson),
    steps = json.decodeSteps(stepsJson),
    reasoning = reasoning,
    seq = seq,
)

internal fun GroupMessage.toEntity(json: Json) = GroupMessageEntity(
    id = id,
    groupId = groupId,
    senderId = senderId,
    senderName = senderName,
    senderType = senderType.name,
    content = content,
    timestamp = timestamp,
    isStreaming = isStreaming,
    delegatedTaskId = delegatedTaskId,
    attachmentsJson = json.encodeToString(ListSerializer(GroupAttachment.serializer()), attachments),
    reactionsJson = json.encodeToString(ListSerializer(GroupReaction.serializer()), reactions),
    stepsJson = json.encodeToString(ListSerializer(GroupToolStep.serializer()), steps),
    reasoning = reasoning,
    seq = seq,
)

internal fun BotScheduleEntity.toModel() = BotSchedule(
    id = id,
    botId = botId,
    groupId = groupId,
    cron = cron,
    instruction = instruction,
    enabled = enabled,
    nextRunAt = nextRunAt,
    lastRunAt = lastRunAt,
    createdAt = createdAt,
)

internal fun BotSchedule.toEntity() = BotScheduleEntity(
    id = id,
    botId = botId,
    groupId = groupId,
    cron = cron,
    instruction = instruction,
    enabled = enabled,
    nextRunAt = nextRunAt,
    lastRunAt = lastRunAt,
    createdAt = createdAt,
)

internal fun Json.decodeAttachments(raw: String): List<GroupAttachment> = runCatching {
    decodeFromString(ListSerializer(GroupAttachment.serializer()), raw)
}.getOrDefault(emptyList())

internal fun Json.decodeReactions(raw: String): List<GroupReaction> = runCatching {
    decodeFromString(ListSerializer(GroupReaction.serializer()), raw)
}.getOrDefault(emptyList())

internal fun Json.decodeSteps(raw: String): List<GroupToolStep> = runCatching {
    decodeFromString(ListSerializer(GroupToolStep.serializer()), raw)
}.getOrDefault(emptyList())
