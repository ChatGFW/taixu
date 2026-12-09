package top.wkbin.taixu.harness

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import top.wkbin.taixu.core.model.workflow.PhoneWorkflowOperation
import top.wkbin.taixu.harness.skill.PhoneSkillCoordinator
import top.wkbin.taixu.harness.skill.PhoneSkillScriptReplay
import top.wkbin.taixu.runtime.gui.GuiAutoDismissFinder
import top.wkbin.taixu.runtime.gui.GuiKey
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiPrimitive
import top.wkbin.taixu.runtime.gui.GuiTaskJournal
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskControl
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskState
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.runtime.virtualdisplay.VirtualScreenToolkit

/**
 * 手机自动化确定性回放、弹窗自动消解、任务日志栅栏与 VLM 漂移接力适配器（自 [PhoneAgentPilot] 拆出）。
 */
internal object PhoneAgentRuntimeHelper {

    sealed interface DeterministicReplayOutcome {
        data class Completed(val message: String, val stepsExecuted: Int) : DeterministicReplayOutcome
        data class FallbackToVlm(val handoffNotes: List<String>, val driftSummary: String) : DeterministicReplayOutcome
        data object NotApplicable : DeterministicReplayOutcome
    }

    suspend fun withJournalGuard(
        journal: GuiTaskJournal?,
        task: PhoneTaskControl,
        block: suspend () -> Pair<Boolean, String>,
    ): Pair<Boolean, String> {
        journal?.refusal()?.let { refusal ->
            task.finish(PhoneTaskState.FAILED)
            return false to refusal
        }
        val entry = journal?.let { j ->
            val created = j.createEntry(taskId = task.hashCode().toLong() and 0xFFFFFFFFL, lifecycle = 1L)
            if (!j.mark(created)) {
                task.finish(PhoneTaskState.FAILED)
                return false to (j.refusal() ?: GuiTaskJournal.STORAGE_MESSAGE)
            }
            created
        }
        return try {
            block()
        } finally {
            entry?.let { journal.clear(it) }
        }
    }

    fun createVirtualDisplayReplayHost(
        session: String,
        coordinator: VirtualDisplayCoordinator,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        ownPackageName: String = TAIXU_OWN_PACKAGE,
    ): PhoneSkillScriptReplay.SkillReplayHost = object : PhoneSkillScriptReplay.SkillReplayHost {
        override val ownPackageName: String = ownPackageName
        private fun canInject(): Boolean = task.isCurrent(version)

        override suspend fun observeScreen(): Pair<ScreenObservation?, Pair<Int, Int>?> {
            val obs = coordinator.observeDisplayTree(session, onlyInteractive = true)
            val size = coordinator.getVideoSize(session)?.takeIf { it.first > 1 && it.second > 1 }
            return obs to size
        }

        override suspend fun launchApp(packageName: String): Boolean {
            if (!canInject()) return false
            return coordinator.launchApp(session, packageName)
        }

        override suspend fun tapPixels(
            x: Int,
            y: Int,
            longPress: Boolean,
            doubleTap: Boolean,
        ): Pair<Boolean, String> {
            val primitive = when {
                longPress -> GuiPrimitive.LongPress(x, y)
                doubleTap -> GuiPrimitive.DoubleTap(x, y)
                else -> GuiPrimitive.Tap(x, y)
            }
            val res = toolkit.execute(session, primitive, ::canInject)
            return res.success to res.message
        }

        override suspend fun swipeRelative(x1: Int, y1: Int, x2: Int, y2: Int): Pair<Boolean, String> {
            val res = toolkit.execute(session, GuiPrimitive.Swipe(x1, y1, x2, y2), ::canInject)
            return res.success to res.message
        }

        override suspend fun setText(text: String): Pair<Boolean, String> {
            val res = toolkit.setText(session, text, ::canInject)
            return res.success to res.message
        }

        override suspend fun pressKey(key: String): Pair<Boolean, String> {
            val guiKey = if (key.equals("home", ignoreCase = true)) GuiKey.HOME else GuiKey.BACK
            val res = toolkit.execute(session, GuiPrimitive.Key(guiKey), ::canInject)
            return res.success to res.message
        }

        override suspend fun waitMs(ms: Long) {
            delay(ms)
        }

        override fun isSafeToContinue(): Boolean = canInject()
    }

    suspend fun tryDeterministicReplay(
        session: String,
        goal: String,
        packageName: String,
        skillCoordinator: PhoneSkillCoordinator?,
        coordinator: VirtualDisplayCoordinator,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        services: PhoneAgentServices?,
    ): DeterministicReplayOutcome {
        val coord = skillCoordinator ?: return DeterministicReplayOutcome.NotApplicable
        val match = coord.findReplayableMatch(goal, packageName)
            ?: return DeterministicReplayOutcome.NotApplicable
        val paramKeys = match.params.keys.joinToString(",").ifEmpty { "-" }
        services?.log(session, "SkillReplayStart skill=${match.skill.name} mode=${match.matchedBy} params=$paramKeys")
        val host = createVirtualDisplayReplayHost(session, coordinator, toolkit, task, version)
        val report = coord.scriptReplay.replay(match.skill.name, match.params, host)
            ?: return DeterministicReplayOutcome.NotApplicable
        services?.log(session, "SkillReplayEnd skill=${match.skill.name} outcome=${report.outcome} completed=${report.completedSteps}/${report.totalSteps} drifts=${report.appVersionDrifts.size}")

        return when (report.outcome) {
            PhoneSkillScriptReplay.ReplayOutcome.DONE -> {
                val summary = buildString {
                    appendLine("[确定性脚本 · 零 Token] 「${match.skill.displayName}」（匹配=${match.matchedBy}，共 ${report.completedSteps} 步）")
                    if (report.appVersionDrifts.isNotEmpty()) {
                        appendLine("版本提示：${report.appVersionDrifts.joinToString("；") { it.summary() }}")
                    }
                    if (report.handoffNotes.isNotEmpty()) {
                        appendLine(report.handoffNotes.joinToString("\n"))
                    }
                }.trimEnd()
                DeterministicReplayOutcome.Completed(summary, report.completedSteps)
            }
            else -> DeterministicReplayOutcome.FallbackToVlm(
                handoffNotes = report.handoffNotes,
                driftSummary = "[脚本漂移 · VLM 接力] ${report.driftSummary ?: "第 ${report.failedStepIndex ?: 1} 步转交视觉模型继续"}",
            )
        }
    }

    suspend fun tryAutoDismissPopup(
        session: String,
        observation: ScreenObservation?,
        displayHeight: Int,
        toolkit: VirtualScreenToolkit,
        task: PhoneTaskControl,
        version: Long,
        services: PhoneAgentServices?,
        ownPackageName: String = TAIXU_OWN_PACKAGE,
    ): GuiNode? {
        val obs = observation ?: return null
        val candidate = GuiAutoDismissFinder.findCandidate(obs, ownPackageName, displayHeight) ?: return null
        val res = toolkit.execute(
            session,
            GuiPrimitive.Tap(candidate.centerX, candidate.centerY),
            canInject = { task.isCurrent(version) },
        )
        if (!res.success) return null
        services?.log(session, "LocalAutoDismiss label=${candidate.label}")
        return candidate.node
    }

    suspend fun saveRecordedWorkflowIfRequested(
        workflowName: String,
        recordingClean: Boolean,
        recording: List<PhoneWorkflowOperation>,
        services: PhoneAgentServices?,
    ): String = when {
        workflowName.isBlank() -> ""
        !recordingClean -> "\n存在人工介入或失败步骤，未自动保存工作流；请在编辑器中手动整理。"
        phoneRecordingIssue(recording) != null -> "\n${phoneRecordingIssue(recording)}"
        services == null -> "\n工作流保存服务未连接，未保存。"
        else -> try { "\n" + services.save(workflowName, recording) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { "\n操作结束，但保存工作流失败：${e.message}" }
    }

    fun screenSize(
        coordinator: VirtualDisplayCoordinator,
        session: String,
        shot: ByteArray,
    ): Pair<Int, Int>? {
        coordinator.getVideoSize(session)?.takeIf { it.first > 1 && it.second > 1 }?.let { return it }
        val (width, height) = VirtualScreenHostActions.imageDimensions(shot)
        return if (width > 1 && height > 1) width to height else null
    }

    fun formatFinishSummary(
        notes: List<String>,
        outcome: String,
        executorLabel: String,
        diagnosticTail: String? = null,
    ): String = buildString {
        append(executorLabel).append('\n').append(outcome)
        if (notes.isNotEmpty()) {
            append("\n操作记录：\n").append(notes.joinToString("\n"))
        }
        if (!diagnosticTail.isNullOrBlank()) {
            append('\n').append(diagnosticTail)
        }
    }

    private const val TAIXU_OWN_PACKAGE = "top.wkbin.taixu"
}
