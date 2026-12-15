package top.wkbin.taixu.ui.chat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator as CircularProgressIndicator
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import top.wkbin.taixu.feature.chat.R
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.theme.semanticColors
import top.wkbin.taixu.ui.components.RuntimeIconName
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyListState
import top.wkbin.taixu.ui.components.RuntimeComposerTextField
import top.wkbin.taixu.ui.components.horizontalEdgeFade
import top.wkbin.taixu.ui.theme.chatBackdropSurface
import top.wkbin.taixu.ui.theme.chatReadingTypography
import top.wkbin.taixu.ui.theme.chatSoftDropShadow

/** 输入区：建议、附件与输入胶囊；排队指令由 ChatPaneContent 在输入框上方独立展示。 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun ChatComposer(
    listState: LazyListState,
    running: Boolean,
    initializing: Boolean,
    status: String?,
    messages: List<HarnessMessage>,
    toolResults: Map<String, ToolResult>,
    workspace: String,
    input: String,
    onInputChanged: (String) -> Unit,
    onSend: () -> Unit, onSendWithoutAnswer: () -> Unit, onPasteLongText: (String) -> Unit,
    onStop: () -> Unit,
    sendMode: ComposerSendMode,
    matchingCommands: List<SlashCommandItem>,
    onApplyCommand: (SlashCommandItem) -> Unit,
    matchingMentions: List<MentionItem>,
    onApplyMention: (MentionItem) -> Unit,
    attachments: List<ChatAttachment>,
    attachmentsProcessing: Boolean,
    onAttachmentsPicked: (List<Uri>, Boolean) -> Unit,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    knownMentionNames: List<String>,
    attachedMentions: List<MentionItem>,
    onRemoveMention: (MentionItem) -> Unit,
    pinnedCapabilities: List<MentionItem>,
    onUnpinMention: (String) -> Unit,
    onOpenSkillsMcp: () -> Unit,
    canCompactContext: Boolean = false,
    compactingContext: Boolean = false,
    onCompactContext: (onFinished: () -> Unit) -> Unit,
    onOpenModels: () -> Unit,
    activeModel: AiModelEntity?,
    approvalMode: ApprovalMode, onOpenApprovalModes: () -> Unit,
    onUpdateReasoning: (String?, String?) -> Unit = { _, _ -> },
    contextUsage: ContextUsage,
    awaitingApproval: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    val pasteLongTextReceiver = rememberPasteLongTextReceiver(onPasteLongText)
    var showAttachSheet by remember { mutableStateOf(false) }; var showSketchSheet by remember { mutableStateOf(false) }; var showFullEditor by remember { mutableStateOf(false) }
    var textFieldValue by remember {
        mutableStateOf(TextFieldValue(input, TextRange(input.length)))
    }

    LaunchedEffect(input) {
        if (textFieldValue.text != input) {
            textFieldValue = TextFieldValue(
                text = input,
                selection = TextRange(input.length),
            )
            if (input.isNotEmpty()) {
                runCatching { focusRequester.requestFocus() }
            }
        }
    }
    val coroutineScope = rememberCoroutineScope()

    val doSend = { dispatch: () -> Unit ->
        // 初始化（会话尚未恢复）期间发送目标未定，禁止误发
        if (!initializing && (input.isNotBlank() || attachments.isNotEmpty())) {
            dispatch()
            coroutineScope.launch {
                delay(60)
                listState.safeScrollToLastItem(animated = true)
            }
        }
    }

    // 父级是测量用 Box：多根子节点会叠画，斜杠面板会盖满、附件会被输入胶囊挡住。
    Column(modifier = Modifier.fillMaxWidth()) {
    if (matchingCommands.isNotEmpty()) {
        SlashCommandPopup(
            commands = matchingCommands,
            onSelect = onApplyCommand,
        )
    }

    if (matchingMentions.isNotEmpty() && textFieldValue.selection.collapsed && textFieldValue.selection.end == input.length) {
        MentionPopup(
            mentions = matchingMentions,
            onSelect = onApplyMention,
        )
    }

    // 附件处理中（复制/压缩/编码）加载指示
    if (attachmentsProcessing) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
            )
            Text(
                stringResource(R.string.chat_attachment_processing),
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    ComposerXuanCatPerch(
        running = running, status = status, typing = input.isNotBlank(), awaitingApproval = awaitingApproval,
        onRevealApproval = { coroutineScope.launch { listState.safeScrollToLastItem(animated = true) } },
        onVoiceText = { text -> onInputChanged(if (input.isBlank()) text else input.trimEnd() + " " + text) },
    )
    val composerShape = RuntimeTheme.shapes.medium
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).chatSoftDropShadow(composerShape),
        shape = composerShape,
        color = chatBackdropSurface(RuntimeTheme.colorScheme.surfaceContainer),
        border = if (running) BorderStroke(1.dp, RuntimeTheme.colorScheme.primary) else null,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 待发送附件：放在输入框上方，避免被胶囊底栏或键盘区域遮挡。
            AttachmentPreviewRow(attachments = attachments, onRemove = onRemoveAttachment)
            // 显式挂载的能力才展示标签；常驻能力从 + 菜单管理。
            val allDisplayItems = remember(pinnedCapabilities, attachedMentions) { attachedMentions.distinctBy { it.id } }
            if (allDisplayItems.isNotEmpty()) {
                val mentionRowState = rememberLazyListState()
                LazyRow(
                    state = mentionRowState,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 1.dp).horizontalEdgeFade(mentionRowState),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(allDisplayItems.size, key = { allDisplayItems[it].id }) { index ->
                        val item = allDisplayItems[index]
                        val isSkill = item.type == MentionType.SKILL
                        val isAttached = attachedMentions.any { it.id == item.id }
                        val isPinned = pinnedCapabilities.any { it.id == item.id }
                        val tagBg = if (isSkill) RuntimeTheme.colorScheme.primaryContainer
                                    else RuntimeTheme.colorScheme.tertiaryContainer
                        val tagColor = if (isSkill) RuntimeTheme.colorScheme.onPrimaryContainer
                                       else RuntimeTheme.colorScheme.onTertiaryContainer

                        Surface(
                            shape = RuntimeTheme.shapes.chip,
                            color = tagBg,
                            modifier = Modifier.clickable {
                                if (isAttached) {
                                    onRemoveMention(item)
                                } else if (isPinned) {
                                    onUnpinMention(item.id)
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier.heightIn(min = 32.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                RuntimeIcon(
                                    item.icon,
                                    Modifier.size(16.dp),
                                    tint = tagColor,
                                )
                                Text(
                                    item.name,
                                    style = RuntimeTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = tagColor,
                                )
                                if (isPinned) {
                                    Surface(
                                        color = tagColor.copy(alpha = 0.18f),
                                        shape = RuntimeTheme.shapes.extraSmall,
                                    ) {
                                        Text(
                                            stringResource(R.string.chat_pinned_badge),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            style = RuntimeTheme.typography.labelSmall,
                                            color = tagColor,
                                        )
                                    }
                                }
                                RuntimeIcon(
                                    RuntimeIconName.Close,
                                    Modifier.size(16.dp),
                                    tint = tagColor,
                                )
                            }
                        }
                    }
                    item {
                        Surface(
                            shape = RuntimeTheme.shapes.chip,
                            color = RuntimeTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.clickable { onOpenSkillsMcp() },
                        ) {
                            Row(
                                modifier = Modifier.heightIn(min = 32.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                RuntimeIcon(
                                    RuntimeIconName.Plus,
                                    Modifier.size(16.dp),
                                    tint = RuntimeTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    stringResource(R.string.chat_attach_button),
                                    style = RuntimeTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            RuntimeComposerTextField(
                    placeholder = {
                        Text(stringResource(if (running) R.string.chat_input_running else R.string.chat_message_placeholder), style = chatReadingTypography().composer, color = RuntimeTheme.colorScheme.onSurfaceVariant)
                    },
                    value = textFieldValue,
                    onValueChange = { newValue ->
                        val updatedValue = if (newValue.text.length < textFieldValue.text.length) {
                            val oldText = textFieldValue.text
                            val deletedPos = newValue.selection.start
                            val baseRegex = buildMentionRegex(knownMentionNames)
                            val regex = Regex("""(${baseRegex.pattern})\s*""")
                            var handled: TextFieldValue? = null
                            for (match in regex.findAll(oldText)) {
                                val range = match.range
                                if (deletedPos in range.first until (range.last + 1)) {
                                    val before = oldText.substring(0, range.first)
                                    val after = oldText.substring((range.last + 1).coerceAtMost(oldText.length))
                                    val resultText = before + after
                                    val newCursor = range.first.coerceAtMost(resultText.length)
                                    handled = TextFieldValue(resultText, TextRange(newCursor))
                                    break
                                }
                            }
                            handled ?: newValue
                        } else {
                            newValue
                        }
                        textFieldValue = updatedValue
                        if (updatedValue.text != input) {
                            onInputChanged(updatedValue.text)
                        }
                    },
                    visualTransformation = run {
                        val mentionColor = RuntimeTheme.colorScheme.primary
                        val mentionBg = RuntimeTheme.colorScheme.primary.copy(alpha = 0.12f)
                        remember(knownMentionNames, mentionColor, mentionBg) {
                            MentionVisualTransformation(knownMentionNames, mentionColor, mentionBg)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .contentReceiver(pasteLongTextReceiver),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                )

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 1.dp),
                itemVerticalAlignment = Alignment.CenterVertically, verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ComposerQuickActions(
                    approvalMode = approvalMode, onOpenApprovalModes = onOpenApprovalModes,
                    activeModel = activeModel, onOpenModels = onOpenModels,
                    onOpenAttachSheet = { showAttachSheet = true }, onOpenFullScreenEditor = { showFullEditor = true },
                )
                // 右侧发送 / 停止控制区。
                val canSend = !initializing && (input.isNotBlank() || attachments.isNotEmpty())
                if (running) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ContextUsageRing(contextUsage)
                        if (canSend) {
                            val (sendContainer, sendContent) = when (sendMode) {
                                ComposerSendMode.STEER -> semanticColors().agent to semanticColors().onAgent
                                ComposerSendMode.NEXT_RUN -> RuntimeTheme.colorScheme.secondary to RuntimeTheme.colorScheme.onSecondary
                            }
                            ComposerSendButton(
                                onClick = { doSend(onSend) },
                                enabled = true,
                                containerColor = sendContainer,
                                contentColor = sendContent,
                            )
                        }

                        ComposerStopButton(onClick = onStop)
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ContextUsageRing(contextUsage)
                        ComposerSendButton(
                            onClick = { doSend(onSend) },
                            enabled = canSend,
                            containerColor = RuntimeTheme.colorScheme.primary,
                            contentColor = RuntimeTheme.colorScheme.onPrimary,
                            onLongClick = { doSend(onSendWithoutAnswer) },
                        )
                    }
                }
            }
        }
    }
    }

    ComposerSheets(
        showAttach = showAttachSheet,
        showSketch = showSketchSheet,
        canCompress = canCompactContext,
        compacting = compactingContext,
        onDismissAttach = { showAttachSheet = false },
        onDismissSketch = { showSketchSheet = false },
        onOpenSketch = { showSketchSheet = true },
        onAttachmentsPicked = onAttachmentsPicked,
        onOpenSkillsMcp = onOpenSkillsMcp,
        onCompactContext = onCompactContext,
    )
    if (showFullEditor) {
        FullScreenComposerDialog(
            text = input, running = running, canSend = !initializing && (input.isNotBlank() || attachments.isNotEmpty()),
            onTextChange = onInputChanged, onSend = { doSend(onSend) }, onDismiss = { showFullEditor = false },
        )
    }
}
