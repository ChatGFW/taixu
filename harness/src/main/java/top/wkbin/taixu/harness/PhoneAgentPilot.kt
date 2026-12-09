package top.wkbin.taixu.harness

import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.model.workflow.PhoneWorkflowOperation
import top.wkbin.taixu.harness.effects.safeTake
import top.wkbin.taixu.harness.skill.PhoneSkillCoordinator
import top.wkbin.taixu.harness.skill.PhoneSkillScriptCompiler
import top.wkbin.taixu.runtime.gui.AccessibilityNodeTreeReader
import top.wkbin.taixu.runtime.gui.GuiTaskJournal
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskControl
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskState
import top.wkbin.taixu.runtime.virtualdisplay.TwinPhonePresence
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.runtime.virtualdisplay.VirtualScreenToolkit

internal fun busyPhoneTaskMessage(
    requestedSession: String,
    owner: String? = null,
): String {
    val active = owner?.takeIf { it.isNotBlank() }
    return if (active != null && active != requestedSession) {
        "已有手机任务在执行（session=$active）。请先停止它；全局同时只能跑一个，避免抢屏黑屏。"
    } else {
        "已有手机任务在执行（session=${active ?: requestedSession}）。请先停止它；全局同时只能跑一个。"
    }
}

internal class PhoneAgentPilot(
    private val providerClient: ProviderClient,
    private val preferences: AgentPreferences,
    private val coordinator: VirtualDisplayCoordinator,
    private val toolkit: VirtualScreenToolkit,
    private val services: PhoneAgentServices? = null,
    private val fallbackMain: (suspend () -> ModelConfig)? = null,
    private val phoneSkillCoordinator: PhoneSkillCoordinator? = null,
    private val taskJournal: GuiTaskJournal? = phoneSkillCoordinator?.defaultTaskJournal?.journal,
) {
    private val stepExecutor = PhoneAgentStepExecutor(coordinator, toolkit, services)

    suspend fun run(
        session: String,
        goal: String,
        packageName: String,
        maxSteps: Int,
        workflowName: String = "",
        allow: Set<String> = emptySet(),
    ): Pair<Boolean, String> = coroutineScope {
        taskJournal?.refusal()?.let { refusal ->
            return@coroutineScope false to refusal
        }
        val task = coordinator.phoneTasks.start(session, currentCoroutineContext()[Job]!!)
            ?: return@coroutineScope false to busyPhoneTaskMessage(session, coordinator.phoneTasks.activeSession())
        try {
            PhoneAgentRuntimeHelper.withJournalGuard(taskJournal, task) {
                services?.log(session, "RunStart executor=phone-agent maxSteps=$maxSteps record=${workflowName.isNotBlank()} allow=$allow")
                val result = runTask(session, goal, packageName, maxSteps.coerceIn(1, 30), task, workflowName, allow)
                when (task.state.value) {
                    PhoneTaskState.CANCELLED, PhoneTaskState.COMPLETED -> Unit
                    else -> {
                        task.finish(if (result.first) PhoneTaskState.COMPLETED else PhoneTaskState.FAILED)
                        coordinator.publishPhoneTaskResult(
                            if (result.first) "任务完成" else "任务未完成 · 查看聊天中的原因",
                            success = result.first,
                        )
                    }
                }
                services?.log(session, "RunEnd success=${result.first} state=${task.state.value}")
                result
            }
        } catch (e: CancellationException) {
            if (task.state.value != PhoneTaskState.CANCELLED) {
                task.finish(PhoneTaskState.CANCELLED)
                coordinator.publishPhoneTaskResult("任务已停止", success = false, cancelled = true)
            }
            throw e
        } catch (e: Exception) {
            task.finish(PhoneTaskState.FAILED)
            services?.log(session, "RunError kind=${e::class.java.simpleName}")
            coordinator.publishPhoneTaskResult("任务执行失败", success = false)
            throw e
        } finally {
            coordinator.phoneTasks.release(session, task)
        }
    }

    private suspend fun runTask(
        session: String,
        goal: String,
        packageName: String,
        maxSteps: Int,
        task: PhoneTaskControl,
        workflowName: String,
        allow: Set<String>,
    ): Pair<Boolean, String> {
        val (model, modelSource) = try {
            resolvePhoneRunModel(preferences, fallbackMain)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false to (e.message ?: "手机操作模型不可用")
        }
        services?.log(session, "ModelConfig source=$modelSource model=${model.model} max_tokens=${model.maxTokens} vision=${model.visionEnabled}")
        val executorLabel = if (modelSource == "main-fallback") "执行者：聊天主模型代跑（未配置专用手机操作模型）。" else "执行者：手机操作模型。"
        val trajectory = services?.trajectoryRecorder?.startRun(session, goal, packageName, model.model, modelSource)
        val recording = mutableListOf<PhoneWorkflowOperation>()
        val recordedSkillSteps = mutableListOf<PhoneSkillScriptCompiler.RecordedSkillStep>()
        var recordingClean = true
        val (matchedSkills, skillHints) = phoneSkillCoordinator?.findPromptHints(goal, packageName)
            ?: (emptyList<top.wkbin.taixu.harness.skill.PhoneSkillRecord>() to null)
        var lastVersion = task.awaitReady()
        val notes = ArrayList<String>(maxSteps)
        val memories = ArrayList<String>(8)
        var recordedOutcome = false
        var step = 0
        var outcomeVoid = false

        fun finalizeRun(success: Boolean, outcome: String): Pair<Boolean, String> {
            if (!recordedOutcome) {
                recordedOutcome = true
                phoneSkillCoordinator?.onTaskFinishedWithTrace(
                    session, goal, packageName, notes,
                    success = success, cleanRun = recordingClean,
                    matchedSkills = matchedSkills, modelOrNetworkFailure = outcomeVoid,
                    recordedSteps = recordedSkillSteps,
                )
            }
            trajectory?.recordFinish(success, step, outcome)
            val diag = trajectory?.timingSummary(step)
            return success to PhoneAgentRuntimeHelper.formatFinishSummary(notes, outcome, executorLabel, diag)
        }

        TwinPhonePresence.requestOpen()
        coordinator.setPhoneTaskTitle(goal.safeTake(40))
        coordinator.reveal(session, "准备分身画面", minimized = true)?.let { notes += it }
        if (coordinator.getDisplayId(session) == null && coordinator.ensureVirtualDisplay(session) == null) {
            outcomeVoid = true
            return finalizeRun(false, "虚拟屏创建失败，手机操作模型无法开始。")
        }
        var replayed = false
        if (workflowName.isBlank()) {
            when (
                val replayOutcome = PhoneAgentRuntimeHelper.tryDeterministicReplay(
                    session, goal, packageName, phoneSkillCoordinator, coordinator, toolkit, task, lastVersion, services,
                )
            ) {
                is PhoneAgentRuntimeHelper.DeterministicReplayOutcome.Completed -> {
                    recordedOutcome = true
                    task.finish(PhoneTaskState.COMPLETED)
                    coordinator.publishPhoneTaskResult("技能脚本已执行完成", success = true)
                    return true to replayOutcome.message
                }
                is PhoneAgentRuntimeHelper.DeterministicReplayOutcome.FallbackToVlm -> {
                    replayed = true
                    notes += replayOutcome.handoffNotes
                }
                PhoneAgentRuntimeHelper.DeterministicReplayOutcome.NotApplicable -> Unit
            }
        }
        if (!replayed && packageName.isNotBlank()) {
            val ready = task.awaitReady()
            if (ready != lastVersion) recordingClean = false
            lastVersion = ready
            val pkg = resolveLaunchablePackage(packageName, coordinator.installedApps())
                ?: return finalizeRun(false, "找不到应用「$packageName」。请改用包名，或不要传 package，让手机操作模型自己打开。")
            if (!task.isCurrent(lastVersion)) return finalizeRun(false, "启动应用前人工介入，任务已停止；请核对页面后重新运行。")
            coordinator.publishPhoneTaskProgress("打开 $pkg", stepIndex = 0)
            if (!coordinator.launchApp(session, pkg)) return finalizeRun(false, "虚拟屏启动应用失败：$pkg")
            recording += PhoneWorkflowOperation("virtual_screen_launch", mapOf("package" to pkg), 900)
            if (!task.isCurrent(lastVersion)) recordingClean = false
            delay(900)
            recordedSkillSteps += PhoneSkillScriptCompiler.RecordedSkillStep(
                action = PhoneAgentAction.Launch(pkg),
                after = coordinator.observeDisplayTree(session, onlyInteractive = true),
                succeeded = true,
            )
        }
        delay(450)
        val progress = PhoneAgentProgress()
        var invalidReplies = 0
        var autoDismissCount = 0
        var request = 0

        try {
            while (step < maxSteps) {
                val version = task.awaitReady()
                if (version != lastVersion) recordingClean = false
                lastVersion = version
                coordinator.phoneTasks.drainGuidance(session).forEach { guidance ->
                    notes += "用户补充指示：$guidance"
                    if (guidance !in memories && memories.size < 24) memories += guidance
                    services?.log(session, "UserGuidance step=${step + 1} len=${guidance.length}")
                }

                val stateStarted = System.nanoTime()
                val shot = coordinator.requestScreenshot(session) ?: run {
                    outcomeVoid = true
                    return finalizeRun(false, "第 ${step + 1} 步截图失败，虚拟屏没有画面。")
                }
                val size = PhoneAgentRuntimeHelper.screenSize(coordinator, session, shot) ?: run {
                    outcomeVoid = true
                    return finalizeRun(false, "第 ${step + 1} 步不知道虚拟屏尺寸，无法换算坐标。")
                }
                val uiObservation = coordinator.observeDisplayTree(session, onlyInteractive = true)
                if (autoDismissCount < 3) {
                    val dismissed = PhoneAgentRuntimeHelper.tryAutoDismissPopup(
                        session, uiObservation, size.second, toolkit, task, version, services,
                    )
                    if (dismissed != null) {
                        autoDismissCount++
                        delay(350)
                        val afterDismiss = coordinator.observeDisplayTree(session, onlyInteractive = true)
                        recordedSkillSteps += PhoneSkillScriptCompiler.RecordedSkillStep(
                            action = PhoneAgentAction.Tap(0, 0, dismissed.id),
                            resolvedNode = dismissed, before = uiObservation, after = afterDismiss, localPopupDismissed = true,
                        )
                        notes += "自动关闭弹窗「${dismissed.text.ifBlank { dismissed.contentDesc }}」"
                        continue
                    }
                }
                val uiTreeSummary = uiObservation?.let {
                    AccessibilityNodeTreeReader.formatIndexedForPhoneAgent(it, size.first, size.second)
                }.orEmpty()
                val stateMs = (System.nanoTime() - stateStarted) / 1_000_000

                val history = if (notes.isEmpty()) "这是第一步。" else "已经做过：\n" + notes.joinToString("\n")
                val memoryBlock = if (memories.isEmpty()) "" else "\n<memory>\n${memories.joinToString("\n") { "- $it" }}\n</memory>"
                val uiStateBlock = if (uiTreeSummary.isBlank()) "" else "\n<ui_state>\n$uiTreeSummary\n</ui_state>"
                val recordingHint = if (workflowName.isNotBlank() && recording.isEmpty() && packageName.isBlank())
                    "\n需要录制可复用工作流，请先用 Launch 打开目标应用，再操作。" else ""
                if (!task.isCurrent(version)) { recordingClean = false; continue }

                val mime = VirtualScreenHostActions.imageMimeType(shot)
                val shotSize = VirtualScreenHostActions.imageDimensions(shot)
                val image = ImagePayloadCompressor.downscaleDataUrl("data:$mime;base64," + Base64.getEncoder().encodeToString(shot))
                val availableSecrets = services?.secretVault?.availableIds().orEmpty()
                val llmStarted = System.nanoTime()
                services?.log(session, "ModelRequest request=${++request} step=${step + 1} display=${coordinator.getDisplayId(session)} displaySize=${size.first}x${size.second} screenshotSize=${shotSize.first}x${shotSize.second} uiNodes=${uiObservation?.nodes?.size ?: 0} stateMs=$stateMs")
                val reply = try {
                    providerClient.chat(
                        model,
                        listOf(
                            ApiMessage(
                                role = "system",
                                content = phoneAgentSystemPrompt(
                                    allow = allow,
                                    availableSecrets = availableSecrets,
                                    hasUiTree = uiTreeSummary.isNotBlank(),
                                ),
                            ),
                            ApiMessage(
                                role = "user",
                                content = buildString {
                                    append("任务：").append(goal).append('\n')
                                    append(history).append(memoryBlock).append(uiStateBlock).append(recordingHint)
                                    if (!skillHints.isNullOrBlank()) append('\n').append(skillHints)
                                    append("\n请根据当前状态和截图输出下一步。")
                                },
                                imageUrls = listOf(image),
                            ),
                        ),
                        sessionKey = session,
                    )
                } catch (e: CancellationException) {
                    outcomeVoid = true
                    throw e
                } catch (e: Exception) {
                    val llmElapsed = (System.nanoTime() - llmStarted) / 1_000_000
                    services?.log(session, "ModelError request=$request elapsedMs=$llmElapsed kind=${e::class.java.simpleName}")
                    outcomeVoid = true
                    return finalizeRun(false, "手机操作模型请求失败：${e.message}")
                }
                val llmMs = (System.nanoTime() - llmStarted) / 1_000_000
                services?.log(session, "ModelResponse request=$request llmMs=$llmMs stateMs=$stateMs inputTokens=${reply.usage.inputTokens} outputTokens=${reply.usage.outputTokens}")
                currentCoroutineContext().ensureActive()
                if (!task.isCurrent(version)) { recordingClean = false; continue }

                val text = reply.content.orEmpty()
                val turn = PhoneAgentTurnParser.parse(text)
                if (turn == null) {
                    services?.log(session, "ActionParseFailed request=$request strike=${invalidReplies + 1}")
                    invalidReplies++
                    if (invalidReplies >= PhoneAgentTurnParser.MAX_INVALID_STRIKES) {
                        return finalizeRun(false, PhoneAgentTurnParser.CIRCUIT_BREAKER_MESSAGE)
                    }
                    notes += PhoneAgentTurnParser.formatMalformedRepairPrompt(text)
                    continue
                }
                invalidReplies = 0
                turn.addedMemory.forEach { item -> if (item !in memories && memories.size < 24) memories += item }

                val frame = MessageDigest.getInstance("SHA-256").digest(shot).joinToString("") { "%02x".format(it) }
                progress.beforeAction(turn.actions.first(), frame)?.let { return finalizeRun(false, it) }
                step++
                val primaryAction = turn.actions.first()
                val stepTitle = phoneAgentStepTitle(text, primaryAction)
                if (!task.isCurrent(version)) { recordingClean = false; continue }

                when (primaryAction) {
                    is PhoneAgentAction.Finish -> {
                        trajectory?.recordStep(step, turn.thought, turn.addedMemory, turn.actions, listOf("finish"), uiObservation?.nodes?.size ?: 0, stateMs, llmMs, 0L, frame)
                        task.finish(PhoneTaskState.COMPLETED)
                        coordinator.publishPhoneTaskResult(primaryAction.message.safeTake(40).ifBlank { "任务完成" }, success = true)
                        val saved = PhoneAgentRuntimeHelper.saveRecordedWorkflowIfRequested(workflowName, recordingClean, recording, services)
                        return finalizeRun(true, primaryAction.message + saved)
                    }
                    is PhoneAgentAction.TakeOver -> {
                        val reason = primaryAction.message.ifBlank { if (primaryAction.confirm) "请确认是否继续" else "登录、验证码或支付" }
                        notes += if (primaryAction.confirm) "$step. 请确认：$reason" else "$step. 请你接手：$reason"
                        recordingClean = false
                        trajectory?.recordStep(step, turn.thought, turn.addedMemory, turn.actions, listOf("take_over"), uiObservation?.nodes?.size ?: 0, stateMs, llmMs, 0L, frame)
                        if (primaryAction.confirm) coordinator.publishPhoneTaskConfirm(session, reason.safeTake(40))
                        else coordinator.publishPhoneTaskHandoff(session, reason.safeTake(40))
                        services?.log(session, "UserWait step=$step confirm=${primaryAction.confirm}")
                        continue
                    }
                    is PhoneAgentAction.Note -> {
                        val memo = primaryAction.message.ifBlank { "当前页面" }
                        if (memo !in memories && memories.size < 24) memories += memo
                        notes += "$step. 记录：$memo"
                        trajectory?.recordStep(step, turn.thought, turn.addedMemory + memo, turn.actions, listOf("noted"), uiObservation?.nodes?.size ?: 0, stateMs, llmMs, 0L, frame)
                        coordinator.publishPhoneTaskProgress(stepTitle, step)
                    }
                    else -> {
                        coordinator.publishPhoneTaskProgress(stepTitle, step)
                        val injectStarted = System.nanoTime()
                        val batchOutcomes = ArrayList<String>(turn.actions.size)
                        var batchSuccess = true
                        for ((idx, act) in turn.actions.withIndex()) {
                            services?.log(session, "Action step=$step sub=${idx + 1}/${turn.actions.size} ${phoneActionLog(act)}")
                            val performed = stepExecutor.perform(session, act, size, uiObservation, task, version)
                            batchOutcomes += performed.message
                            if (!task.isCurrent(version)) {
                                recordingClean = false
                                batchSuccess = false
                                notes += "$step. ${phoneActionLabel(act)} 期间人工介入，部分输入可能已发出；重新截图核对。"
                                break
                            }
                            val waitMs = when (act) {
                                is PhoneAgentAction.Wait -> act.durationMs
                                is PhoneAgentAction.Launch -> 900L
                                else -> if (idx < turn.actions.lastIndex) 220L else 700L
                            }
                            if (!performed.success) {
                                batchSuccess = false
                                recordingClean = false
                                notes += "$step. $stepTitle：执行失败；${performed.message}"
                                coordinator.publishPhoneTaskProgress(performed.message.safeTake(40), step)
                                break
                            }
                            if ((act is PhoneAgentAction.Type || act is PhoneAgentAction.TypeSecret) && performed.resolvedRelativePoint != null) {
                                val (fx, fy) = performed.resolvedRelativePoint
                                recording += PhoneWorkflowOperation("virtual_screen_click", mapOf("x" to "$fx", "y" to "$fy"), 180L)
                            }
                            act.workflowOperation(waitMs, performed.message.removePrefix("启动 "), performed.resolvedRelativePoint)
                                ?.let { recording += it }
                            delay(waitMs)
                            val stepAfter = coordinator.observeDisplayTree(session, onlyInteractive = true)
                            recordedSkillSteps += PhoneSkillScriptCompiler.RecordedSkillStep(
                                action = act,
                                resolvedNode = performed.resolvedNode,
                                before = uiObservation,
                                after = stepAfter,
                                succeeded = true,
                            )
                        }
                        val injectMs = (System.nanoTime() - injectStarted) / 1_000_000
                        services?.log(session, "Injection step=$step batchSize=${turn.actions.size} success=$batchSuccess elapsedMs=$injectMs")
                        trajectory?.recordStep(step, turn.thought, turn.addedMemory, turn.actions, batchOutcomes, uiObservation?.nodes?.size ?: 0, stateMs, llmMs, injectMs, frame)
                        if (!task.isCurrent(version)) continue
                        if (batchSuccess) {
                            notes += "$step. $stepTitle：已发出，等待画面核验；${batchOutcomes.joinToString(" → ")}"
                        }
                        progress.afterAction(batchSuccess)?.let { return finalizeRun(false, it) }
                    }
                }
            }
        } finally {
            if (!recordedOutcome) {
                recordedOutcome = true
                phoneSkillCoordinator?.onTaskFinished(
                    session, goal, packageName, notes,
                    success = false, cleanRun = recordingClean,
                    matchedSkills = matchedSkills, modelOrNetworkFailure = outcomeVoid,
                )
            }
        }
        return finalizeRun(false, "已达到 $maxSteps 步，任务还没有完成。可以把下一步再交给手机操作模型。")
    }
}
