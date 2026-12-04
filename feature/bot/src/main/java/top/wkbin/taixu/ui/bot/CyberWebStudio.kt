package top.wkbin.taixu.ui.bot

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.core.model.bot.BotAssignment
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.core.model.bot.GroupMessage
import top.wkbin.taixu.core.model.bot.GroupTodoItem

/**
 * 嵌入轻量 HTML5 Canvas 2D 游戏引擎的赛博工作室：
 * 60fps requestAnimationFrame 渲染、原生双指缩放平移、物理粒子与实时 Bot 协作连线。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun CyberWebStudio(
    members: List<Bot>,
    messages: List<GroupMessage>,
    assignments: List<BotAssignment>,
    onSelectBot: (Bot) -> Unit,
    onOpenBot: (String) -> Unit,
    onCancelAssignment: (String) -> Unit,
    onContinueAssignment: suspend (String, String, String) -> Unit,
    onBackToChat: () -> Unit,
    modifier: Modifier = Modifier,
    onDispatchTask: (botId: String?, prompt: String) -> Unit = { _, _ -> },
    onAddTodo: (String) -> Unit = {},
    onToggleTodo: (String, Boolean) -> Unit = { _, _ -> },
    waitingSessions: List<OfficeWait> = emptyList(),
    todos: List<GroupTodoItem> = emptyList(),
    secretWaitingBotIds: Set<String> = emptySet(),
    browserTakeoverActive: Boolean = false,
    onOpenConnectors: () -> Unit = {},
    onOpenBrowserTakeover: () -> Unit = {},
    footer: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentCancel by rememberUpdatedState(onCancelAssignment)
    val currentContinue by rememberUpdatedState(onContinueAssignment)
    var continueTarget by rememberSaveable { mutableStateOf<String?>(null) }
    assignments.firstOrNull { it.id == continueTarget }?.let { task ->
        GroupAssignmentContinueDialog(task, { continueTarget = null }, onContinueAssignment)
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var boardOpen by rememberSaveable { mutableStateOf(false) }
    var darkCanvas by rememberSaveable { mutableStateOf(false) }
    var showAchievements by rememberSaveable { mutableStateOf(false) }
    var progress by remember { mutableStateOf(CyberStudioProgressStore.load(context)) }
    BackHandler(enabled = boardOpen) { boardOpen = false }
    LaunchedEffect(selectedId, members) {
        if (selectedId != null && members.none { it.id == selectedId }) selectedId = null
    }

    val streamingBySender = remember(messages) { messages.filter { it.isStreaming }.associateBy { it.senderId } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val assignmentByBot = remember(assignments, now) {
        assignments.groupBy { it.botId }.mapValues { (_, tasks) ->
            tasks.firstOrNull { it.status.isActive } ?: tasks.maxByOrNull { it.finishedAt ?: it.startedAt }
        }
    }
    val states = remember(members, streamingBySender, assignmentByBot) {
        members.associate { bot ->
            bot.id to computeMemberAvatarState(bot, streamingBySender[bot.id], assignmentByBot[bot.id])
        }
    }
    val waitingSessionIds = remember(waitingSessions) { waitingSessions.map { it.sessionId }.toSet() }
    val liveTextByBot = members.associate { bot ->
        bot.id to liveStatusText(streamingBySender[bot.id], assignmentByBot[bot.id])
    }
    val reportLinks = remember(assignments, members, now) { officeCollaborationLinks(assignments, members, now) }
    val boardTasks = remember(assignments, todos, members, now) { buildOfficeBoardTasks(assignments, todos, members, now) }

    val stateLabels = states.mapValues { (_, st) -> officeStateLabel(st) }
    val currentDispatch by rememberUpdatedState(onDispatchTask)
    val currentAddTodo by rememberUpdatedState(onAddTodo)
    val currentToggleTodo by rememberUpdatedState(onToggleTodo)
    val currentOpenConnectors by rememberUpdatedState(onOpenConnectors)
    val currentOpenTakeover by rememberUpdatedState(onOpenBrowserTakeover)
    val stateJson = remember(
        members, states, stateLabels, assignmentByBot, assignments, todos,
        waitingSessionIds, secretWaitingBotIds, liveTextByBot, reportLinks, selectedId, darkCanvas, browserTakeoverActive, now,
    ) {
        buildStudioStateJson(
            members = members,
            states = states,
            stateLabels = stateLabels,
            assignmentByBot = assignmentByBot,
            assignments = assignments,
            todos = todos,
            waitingSessionIds = waitingSessionIds,
            secretWaitingBotIds = secretWaitingBotIds,
            liveTextByBot = liveTextByBot,
            links = reportLinks,
            selectedId = selectedId,
            darkCanvas = darkCanvas,
            browserTakeover = browserTakeoverActive,
            nowMs = now,
        )
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(stateJson, pageLoaded) {
        if (pageLoaded) {
            webViewRef?.evaluateJavascript("window.updateStudioState($stateJson);", null)
        }
    }
    DisposableEffect(Unit) {
        onDispose { webViewRef?.destroy() }
    }

    Box(modifier.fillMaxSize().testTag("group-cyber-studio")) {
        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("cyber-web-studio"),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(0xFFEAF2FC.toInt())
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = true
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(msg: ConsoleMessage): Boolean = true
                    }
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onSelectBot(botId: String) {
                                post {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedId = if (selectedId == botId) null else botId
                                }
                            }

                            @JavascriptInterface
                            fun onGameEvent(xpDelta: Int) {
                                post {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    progress = progress.copy(xp = progress.xp + xpDelta)
                                    CyberStudioProgressStore.save(context, progress)
                                }
                            }

                            @JavascriptInterface
                            fun dispatchTask(botId: String, prompt: String) {
                                val clean = prompt.trim()
                                if (clean.isEmpty()) return
                                post {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentDispatch(botId.takeIf { it.isNotBlank() }, clean)
                                }
                            }

                            @JavascriptInterface
                            fun addTodoItem(title: String) {
                                val clean = title.trim()
                                if (clean.isEmpty()) return
                                post { currentAddTodo(clean) }
                            }

                            @JavascriptInterface
                            fun toggleTodoItem(todoId: String, done: Boolean) {
                                post { currentToggleTodo(todoId, done) }
                            }

                            @JavascriptInterface
                            fun cancelTask(taskId: String) {
                                if (taskId.isBlank()) return
                                post {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentCancel(taskId)
                                }
                            }

                            @JavascriptInterface
                            fun continueTask(taskId: String, instruction: String) {
                                val clean = instruction.trim()
                                if (taskId.isBlank() || clean.isEmpty()) return
                                post {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    scope.launch {
                                        currentContinue(taskId, clean, java.util.UUID.randomUUID().toString())
                                    }
                                }
                            }
                            @JavascriptInterface
                            fun openConnectorsHub() {
                                post { currentOpenConnectors() }
                            }

                            @JavascriptInterface
                            fun openBrowserTakeover() {
                                post { currentOpenTakeover() }
                            }
                        },
                        "TaixuBridge",
                    )
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            pageLoaded = true
                            view?.evaluateJavascript("window.updateStudioState($stateJson);", null)
                        }
                    }
                    val html = ctx.assets.open("cyber_studio_engine.html").bufferedReader().use { it.readText() }
                    loadDataWithBaseURL("https://taixu.local/", html, "text/html", "utf-8", null)
                    webViewRef = this
                }
            },
        )

        CyberWebTopHud(
            memberCount = members.size,
            busyCount = states.values.count { it != BotAvatarState.IDLE },
            level = progress.level,
            boardCount = boardTasks.size,
            darkCanvas = darkCanvas,
            onBackToChat = onBackToChat,
            onBoost = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                webViewRef?.evaluateJavascript("window.triggerBoostEffect();", null)
                progress = progress.copy(xp = progress.xp + (members.size.coerceAtLeast(1) * 5))
                CyberStudioProgressStore.save(context, progress)
            },
            onOpenAchievements = { showAchievements = true },
            onOpenBoard = { boardOpen = true },
            onToggleTheme = { darkCanvas = !darkCanvas },
        )

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            val selected = members.firstOrNull { it.id == selectedId }
            val selectedTask = selected?.let { assignmentByBot[it.id] }
            if (selected != null) {
                OfficeActorCard(
                    bot = selected,
                    state = states[selected.id] ?: BotAvatarState.IDLE,
                    task = selectedTask,
                    liveText = liveTextByBot[selected.id],
                    onMention = { onSelectBot(selected) },
                    onProfile = { onOpenBot(selected.id) },
                    onCancel = { selectedTask?.let { onCancelAssignment(it.id) } },
                    onContinue = { selectedTask?.let { continueTarget = it.id } },
                    onDismiss = { selectedId = null },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            footer()
        }

        if (boardOpen) {
            OfficeTaskBoardOverlay(
                tasks = boardTasks,
                onClose = { boardOpen = false },
                onFocusOwner = { task ->
                    boardOpen = false
                    selectedId = task.botId
                },
            )
        }
        if (showAchievements) {
            CyberAchievementsDialog(state = progress, onDismiss = { showAchievements = false })
        }
    }
}
