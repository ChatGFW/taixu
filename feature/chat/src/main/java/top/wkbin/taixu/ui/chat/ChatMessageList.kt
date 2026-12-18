package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.CapabilityEvent
import top.wkbin.taixu.harness.ModelSwitchEvent
import top.wkbin.taixu.harness.TurnChangesEvent
import top.wkbin.taixu.harness.SkillSuggestion
import top.wkbin.taixu.harness.TaskDelivery
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolCallStreamProgress
import top.wkbin.taixu.harness.checkpoint.RewindScope
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.runtime.WorkspaceProject
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.Dp
import top.wkbin.taixu.core.database.AgentApprovalRequestEntity
import top.wkbin.taixu.core.database.AgentPlanEntity
import top.wkbin.taixu.harness.compaction.CompactionSnapshot
import top.wkbin.taixu.harness.AskUserQuestions
import top.wkbin.taixu.harness.session.ConversationBranch
import top.wkbin.taixu.harness.session.MessageVariantSwitcher

/** 工具卡片折叠状态 Saver：Map 不能存入 Bundle，故把 entries 转为安全的 ArrayList<Pair<String, Boolean>>。
 */
private val ExpandedOverridesSaver = Saver<Map<String, Boolean>, ArrayList<Pair<String, Boolean>>>(
    save = { state -> ArrayList(state.map { (key, value) -> key to value }) },
    restore = { saved -> saved.toMap() },
)

/**
 * 消息流 LazyColumn：骨架屏、空态引导、压缩横幅、任务看板、消息渲染项与审批卡。
 */
@Composable
internal fun ChatMessageList(
    modifier: Modifier = Modifier,
    listState: LazyListState,
    messages: List<HarnessMessage>,
    toolResults: Map<String, ToolResult>,
    initializing: Boolean,
    running: Boolean,
    status: String?,
    /** 前台会话正在流式生成的工具参数预览；仅 write/edit 用于任务行实时跳动。 */
    toolProgress: ToolCallStreamProgress? = null,
    workspace: String,
    workspaceProject: WorkspaceProject?,
    onboardingPrivilege: OnboardingPrivilege?,
    thinkingExpanded: Boolean,
    thinkingAutoTranslate: Boolean = false,
    chatRoundCollapse: Boolean = false,
    thinkingLive: Boolean,
    liveThinkingMessageId: String?,
    lastAssistantMessageId: String?,
    onNavigateToSettings: (() -> Unit)? = null,
    knownMentionNames: List<String>,
    onSelectCommand: (SlashCommandItem) -> Unit,
    onEditMessage: (UserMessage) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onCreateBranch: (String) -> Unit,
    onRewindMessage: (String, RewindScope) -> Unit = { _, _ -> },
    onRegenerate: () -> Unit,
    onRetryTool: (String) -> Unit,
    onOpenFile: ((String, String) -> Unit)?,
    activeCompaction: CompactionSnapshot?,
    activePlan: AgentPlanEntity?,
    pendingApprovals: List<AgentApprovalRequestEntity>,
    onResolveApproval: (String, Boolean, Boolean) -> Unit,
    onResolveQuestion: (String, String) -> Unit = { _, _ -> },
    onViewSubagentLanes: () -> Unit = {},
    subagentBranches: List<ConversationBranch> = emptyList(),
    onOpenSubagent: (ConversationBranch) -> Unit = {},
    hiddenSkillSuggestions: Set<String> = emptySet(),
    onApplySkillSuggestion: (SkillSuggestion, Boolean) -> Unit = { _, _ -> },
    onDismissSkillSuggestion: (String) -> Unit = {},
    messageVariants: Map<String, MessageVariantSwitcher> = emptyMap(),
    onSwitchMessageVariant: (String) -> Unit = {},
    /** 底部输入区叠在列表之上时，末条消息需额外留白。 */
    bottomContentPadding: Dp = 8.dp,
) {
    // 折叠状态用自定义 Saver：Map 不能直接存入 Bundle（会抛 IllegalArgumentException）
    var expandedOverrides by rememberSaveable(stateSaver = ExpandedOverridesSaver) { mutableStateOf(mapOf<String, Boolean>()) }

    val reveal = rememberRoundRevealState()
    val renderItems = rememberChatRenderItems(messages, toolResults, expandedOverrides, chatRoundCollapse, reveal.limits)
    val renderedAssistantIds = remember(renderItems) { renderedAssistantTextIds(renderItems) }
    val timelineFocus = LocalChatTimelineFocus.current
    val timelineItems = LocalChatTimelineItems.current
    val timelineSnapshot = ChatTimelineSnapshot(renderItems, timelineFocus?.value)
    androidx.compose.runtime.SideEffect { timelineItems?.value = timelineSnapshot }
    val toolbarIds = remember(messages, running) { assistantToolbarIds(messages, running) }
    val lastInputIndex = remember(messages) { messages.indexOfLast { it is UserMessage } }
    val turnLabelKeys = remember(renderItems) { assistantTurnLabelKeys(renderItems) }
    val waitingForFirstOutput = remember(
        // 仅依赖末条消息内容签名，避免流式期间每帧扫描历史。
        messages.lastOrNull()?.id,
        messages.lastOrNull()?.let { last ->
            when (last) {
                is AssistantText -> "${last.text.length}:${last.reasoning?.length ?: 0}"
                is ToolCall -> "tool:${last.id}"
                else -> "other:${last.id}"
            }
        },
        running,
    ) {
        isWaitingForFirstToken(messages, running)
    }
    val showToolPreview = running && toolProgress?.let { it.name == "write" || it.name == "edit" } == true
    LazyColumn(
        state = listState,
        // EdgeEffect 的拖拽分派可能残留 pending scroll，触发 LazyListState 框架校验闪退。
        overscrollEffect = null,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp,
            bottom = bottomContentPadding,
        ),
    ) {
        if (initializing) {
            item { ChatMessageSkeleton(modifier = Modifier.padding(vertical = 16.dp)) }
        } else {
            if (messages.isEmpty()) {
                item {
                    EmptyChatGuidance(
                        workspaceProject = workspaceProject,
                        onboardingPrivilege = onboardingPrivilege,
                        onSelectCommand = onSelectCommand,
                    )
                }
            }
            // 上下文压缩透明度横幅：真实折叠条数 + 摘要原地展开预览。
            activeCompaction?.let { snapshot ->
                item(key = "session_compaction_banner") {
                    CompactionBanner(
                        snapshot = snapshot,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            }
            itemsIndexed(renderItems, key = { _, item -> renderItemKey(item, messageVariants, renderedAssistantIds) }) { index, item ->
                if (index > 0) Spacer(Modifier.height(chatTimelineItemSpacing(renderItems[index - 1], item).dp))
                if (item.stableKey in turnLabelKeys) AssistantTurnLabel()
                when (item) {
                    is ToolStepsItem -> ToolStepsCard(item, toolResults, messages, workspace, onOpenFile, running, status,
                        thinkingExpanded, onRetryTool, running && item.steps.first().stepRawIndex > lastInputIndex,
                        liveThinkingMessageId.takeIf { thinkingLive }, thinkingAutoTranslate, onNavigateToSettings,
                        toolStepsVariantSwitcher(item, messageVariants, renderedAssistantIds), onSwitchMessageVariant)
                    is ChatRenderItem.CollapseButtonItem -> {
                        RoundCollapseButton(
                            item = item,
                            onToggle = {
                                timelineFocus?.value = null
                                val wasExpanded = item.isExpanded
                                expandedOverrides = expandedOverrides + (item.roundKey to !wasExpanded)
                                reveal.onToggled(item, wasExpanded, chatRoundCollapse)
                            },
                        )
                    }
                    is ChatRenderItem.ReasoningItem -> ReasoningRow(item, thinkingExpanded,
                        thinkingLive && item.messageId == liveThinkingMessageId, thinkingAutoTranslate,
                        onNavigateToSettings, messageVariants[item.messageId], onSwitchMessageVariant,
                        item.messageId !in renderedAssistantIds)
                    is ChatRenderItem.MessageItem -> {
                        when (val message = item.message) {
                            is CapabilityEvent -> CapabilityEventCard(message)
                            is TaskDelivery -> TaskDeliveryCard(message, workspace)
                            is SkillSuggestion -> if (message.id !in hiddenSkillSuggestions) {
                                SkillSuggestionCard(
                                    suggestion = message,
                                    onCreate = { onApplySkillSuggestion(message, true) }, onUpdate = { onApplySkillSuggestion(message, false) },
                                    onDismiss = { onDismissSkillSuggestion(message.id) },
                                )
                            }
                            is ModelSwitchEvent -> ModelSwitchCard(message)
                            is TurnChangesEvent -> TurnChangesCard(message)
                            is UserMessage -> MessageMetaRevealBox(message.id, message.createdAt, alignEnd = true) {
                                UserBubble(
                                    message = message,
                                    knownMentionNames = knownMentionNames,
                                    onEdit = { onEditMessage(message) },
                                    onDelete = { onDeleteMessage(message.id) },
                                    onCreateBranch = { onCreateBranch(message.id) },
                                    onRewind = { scope -> onRewindMessage(message.id, scope) },
                                    variantSwitcher = messageVariants[message.id],
                                    onSwitchVariant = onSwitchMessageVariant,
                                )
                            }
                            is AssistantText -> MessageMetaRevealBox(message.id, message.createdAt, alignEnd = false, message.modelId, message.totalMs) {
                                AssistantBubble(
                                    // 思考已作为链内步骤渲染时，气泡不再重复展示。
                                    message = if (item.showReasoning) message else message.copy(reasoning = null),
                                    defaultExpanded = thinkingExpanded,
                                    live = isAssistantMessageStreaming(running, thinkingLive, message.id, message.totalMs != null, liveThinkingMessageId, lastAssistantMessageId, item.rawIndex, lastInputIndex),
                                    showRegenerate = !running && message.id == lastAssistantMessageId, prominentActions = message.id in toolbarIds,
                                    onRegenerate = onRegenerate,
                                    onCreateBranch = { onCreateBranch(message.id) },
                                    autoTranslate = thinkingAutoTranslate,
                                    onNavigateToSettings = onNavigateToSettings,
                                    variantSwitcher = messageVariants[message.id],
                                    onSwitchVariant = onSwitchMessageVariant,
                                )
                            }
                            is ToolCall -> {
                                val rawIndex = item.rawIndex
                                if (message.tool == HarnessTool.SUBAGENT) {
                                    SubagentCard(
                                        call = message,
                                        result = toolResults[message.id],
                                        subagentBranches = subagentBranches,
                                        onOpenSubagent = onOpenSubagent,
                                        onViewDetails = onViewSubagentLanes,
                                    )
                                } else {
                                    Column {
                                        ToolCard(
                                            call = message,
                                            result = toolResults[message.id],
                                            workspace = workspace,
                                            onOpenFile = onOpenFile,
                                            running = running, executing = running && item.rawIndex > lastInputIndex,
                                            liveStatus = status,
                                            showReasoning = message.reasoning != null &&
                                                !reasoningAlreadyShown(messages, rawIndex, message.reasoning),
                                            defaultExpanded = thinkingExpanded,
                                            onRetry = { onRetryTool(message.id) },
                                        )
                                        messageVariants[message.id]?.let { sw -> Row(Modifier.fillMaxWidth().padding(top = 2.dp)) { MessageVariantSwitcherRow(sw, onSwitchMessageVariant) } }
                                    }
                                }
                            }
                            is ToolResult -> Unit
                        }
                    }
                }
            }
            if (showToolPreview) {
                item(key = "tool_arguments_preview") { ToolArgumentsPreviewRow(toolProgress) }
            }
            if (waitingForFirstOutput && !showToolPreview) {
                item(key = "assistant_generation_placeholder") {
                    Spacer(Modifier.height(12.dp))
                    AssistantTurnLabel()
                    ChatTypingIndicator(messages.getOrNull(lastInputIndex)?.id ?: "first_output", messages.getOrNull(lastInputIndex)?.createdAt)
                }
            }
        }
        item {
            pendingApprovals.firstOrNull()?.let { request ->
                if (request.toolName == AskUserQuestions.TOOL_NAME) {
                    AskUserCard(
                        request = request,
                        onAnswer = onResolveQuestion,
                        onSkip = { onResolveApproval(request.id, false, false) },
                    )
                } else {
                    ApprovalRequestCard(
                        request = request,
                        onApprove = { rememberForSession -> onResolveApproval(request.id, true, rememberForSession) },
                        onReject = { onResolveApproval(request.id, false, false) },
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
internal fun ChatMessageSkeleton(modifier: Modifier = Modifier) {
    val brush = shimmerBrush()
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        // 用户消息占位（右侧）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.65f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp))
                    .background(brush),
            )
        }
        Spacer(Modifier.height(16.dp))
        // 助手消息占位（左侧）
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(brush),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .height(14.dp)
                    .clip(RuntimeTheme.shapes.tiny)
                    .background(brush),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.55f)
                    .height(14.dp)
                    .clip(RuntimeTheme.shapes.tiny)
                    .background(brush),
            )
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.7f)
                    .height(60.dp)
                    .clip(RuntimeTheme.shapes.chip)
                    .background(brush),
            )
        }
        Spacer(Modifier.height(16.dp))
        // 用户消息占位 2
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.45f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp))
                    .background(brush),
            )
        }
    }
}

@Composable
private fun shimmerBrush(): Brush {
    val transition = rememberInfiniteTransition(label = "chatShimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "chatShimmerTranslate",
    )
    val shimmerColors = listOf(
        RuntimeTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
        RuntimeTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.25f),
        RuntimeTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
    )
    return Brush.linearGradient(
        colors = shimmerColors,
        start = Offset(translateAnim - 200f, 0f),
        end = Offset(translateAnim, 0f),
    )
}

