package top.wkbin.taixu.harness.skill

import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.harness.PhoneAgentAction
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneSkillScriptReplayAndHandoffTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeReplayHost(
        initialScreen: ScreenObservation? = null,
    ) : PhoneSkillScriptReplay.SkillReplayHost {
        var nowNanos: Long = -2_000_000_000L
        var screen: ScreenObservation? = initialScreen
        var safeToContinue: Boolean = true
        val actions = mutableListOf<String>()
        var onLaunch: ((String) -> Unit)? = null
        var onTap: ((Int, Int) -> Unit)? = null
        var onSetText: ((String) -> Unit)? = null

        override val ownPackageName: String = "top.wkbin.taixu"

        override suspend fun observeScreen(): Pair<ScreenObservation?, Pair<Int, Int>?> =
            screen to (1080 to 2400)

        override suspend fun launchApp(packageName: String): Boolean {
            actions += "launch:$packageName"
            onLaunch?.invoke(packageName)
            return true
        }

        override suspend fun tapPixels(x: Int, y: Int, longPress: Boolean, doubleTap: Boolean): Pair<Boolean, String> {
            actions += "tap:$x,$y"
            onTap?.invoke(x, y)
            return true to "tapped"
        }

        override suspend fun swipeRelative(x1: Int, y1: Int, x2: Int, y2: Int): Pair<Boolean, String> {
            actions += "swipe:$x1,$y1->$x2,$y2"
            return true to "swiped"
        }

        override suspend fun setText(text: String): Pair<Boolean, String> {
            actions += "text:$text"
            onSetText?.invoke(text)
            return true to "typed"
        }

        override suspend fun pressKey(key: String): Pair<Boolean, String> {
            actions += "key:$key"
            return true to "pressed"
        }

        override suspend fun waitMs(ms: Long) {
            nowNanos += ms * 1_000_000L
        }

        override fun isSafeToContinue(): Boolean = safeToContinue
        override fun nanoTime(): Long = nowNanos
    }

    private fun node(
        id: Int,
        text: String = "",
        resId: String = "",
        pkg: String = "com.example.note",
        cls: String = "android.widget.Button",
        clickable: Boolean = true,
        editable: Boolean = false,
        bounds: Rect = Rect(100, 100, 300, 180),
    ) = GuiNode(
        id = id,
        text = text,
        contentDesc = "",
        resourceId = resId,
        className = cls,
        packageName = pkg,
        clickable = clickable,
        scrollable = false,
        editable = editable,
        bounds = bounds,
    )

    private fun createAndAcceptSkill(
        store: PhoneSkillStore,
        name: String,
        displayName: String,
        pkg: String,
        script: PhoneSkillScript,
    ) {
        val body = """
            ## 入口
            打开 $pkg。
            ## 步骤
            - 执行操作
            ## 容易出错的地方
            - 等待响应
            ## 怎样算办成
            状态完成
            ## 什么时候停下交给你
            敏感操作交还人工
        """.trimIndent()
        val rec = PhoneSkillRecord(
            name = name,
            displayName = displayName,
            description = displayName,
            whenToUse = displayName,
            apps = listOf(pkg),
            state = PhoneSkillState.DRAFT,
        )
        assertTrue(store.saveDraft(rec, body).isSuccess)
        assertNotNull(store.acceptDraft(name))
        assertTrue(store.saveScript(name, script).isSuccess)
    }

    @Test
    fun `replay auto-dismisses permission popup verifies postconditions and promotes skill`() = runBlocking {
        val store = PhoneSkillStore(tempFolder.newFolder("skills_happy"))
        val pkg = "com.example.note"
        val script = PhoneSkillScript(
            parameters = listOf(SkillScriptParameter("title", "标题")),
            steps = listOf(
                SkillScriptStep(
                    action = SkillStepAction.Launch(pkg),
                    expect = SkillPostcondition.AppForeground(pkg),
                ),
                SkillScriptStep(
                    action = SkillStepAction.Tap(SkillSelector(text = "新建", resourceId = "$pkg:id/fab_add", packageName = pkg)),
                    expect = SkillPostcondition.NodeExists(SkillSelector(resourceId = "$pkg:id/title_edit", packageName = pkg)),
                ),
                SkillScriptStep(
                    action = SkillStepAction.TypeText(
                        selector = SkillSelector(resourceId = "$pkg:id/title_edit", packageName = pkg),
                        paramName = "title",
                    ),
                    expect = SkillPostcondition.NodeExists(SkillSelector(text = "保存", resourceId = "$pkg:id/save_btn", packageName = pkg)),
                ),
            ),
            apps = listOf(SkillAppFingerprint(pkg)),
        )
        createAndAcceptSkill(store, "phone-note-new", "新建笔记", pkg, script)

        // 先显示应用内提示弹窗遮挡 "新建" 按钮，点击「知道了」后显示主页
        val popupObs = ScreenObservation(
            packageName = pkg,
            activityName = "PromoDialog",
            nodes = listOf(node(0, text = "知道了", resId = "$pkg:id/btn_know", pkg = pkg, bounds = Rect(500, 1200, 900, 1300))),
        )
        val homeObs = ScreenObservation(pkg, "Home", listOf(node(0, text = "新建", resId = "$pkg:id/fab_add", pkg = pkg, bounds = Rect(800, 1800, 960, 1960))))
        val editorObs = ScreenObservation(
            pkg,
            "Editor",
            listOf(
                node(0, resId = "$pkg:id/title_edit", pkg = pkg, editable = true, cls = "android.widget.EditText", bounds = Rect(100, 300, 900, 420)),
                node(1, text = "保存", resId = "$pkg:id/save_btn", pkg = pkg, bounds = Rect(820, 120, 980, 200)),
            ),
        )

        val host = FakeReplayHost(initialScreen = ScreenObservation("com.android.launcher", "Home", emptyList()))
        host.onLaunch = { host.screen = popupObs }
        host.onTap = { x, _ ->
            host.screen = when {
                x in 500..900 && host.screen === popupObs -> homeObs
                x in 800..960 && host.screen === homeObs -> editorObs
                else -> host.screen
            }
        }

        val report = PhoneSkillScriptReplay(store).replay("phone-note-new", mapOf("title" to "会议纪要"), host)
        assertNotNull(report)
        assertEquals(PhoneSkillScriptReplay.ReplayOutcome.DONE, report!!.outcome)
        assertEquals(3, report.completedSteps)
        assertFalse(report.needsRelearn)
        assertEquals(listOf("知道了"), report.traces[1].autoDismissedLabels)
        // TRIAL -> TRUSTED 晋升
        assertEquals(PhoneSkillState.TRUSTED, store.getRecord("phone-note-new")!!.state)
    }

    @Test
    fun `drift hands off to VLM after miss accounting and safety block records VOID without penalty`() = runBlocking {
        val store = PhoneSkillStore(tempFolder.newFolder("skills_drift"))
        val pkg = "com.example.pay"
        val script = PhoneSkillScript(
            steps = listOf(
                SkillScriptStep(
                    action = SkillStepAction.Tap(SkillSelector(text = "入口", resourceId = "$pkg:id/entry", packageName = pkg)),
                    expect = SkillPostcondition.ScreenChanged,
                ),
            ),
            apps = listOf(SkillAppFingerprint(pkg)),
        )
        createAndAcceptSkill(store, "phone-pay-open", "打开入口", pkg, script)

        // 1. 被系统中断 STOPPED => VOID（不记 MISS）
        val stopHost = FakeReplayHost(ScreenObservation(pkg, "A", listOf(node(0, text = "入口", resId = "$pkg:id/entry", pkg = pkg))))
        stopHost.safeToContinue = false
        val stoppedReport = PhoneSkillScriptReplay(store).replay("phone-pay-open", emptyMap(), stopHost)!!
        assertEquals(PhoneSkillScriptReplay.ReplayOutcome.STOPPED, stoppedReport.outcome)
        assertFalse(stoppedReport.needsRelearn)
        assertEquals(0, store.getRecord("phone-pay-open")!!.missCount)

        // 2. 控件漂移消失 NOT_FOUND => MISS + handoffNotes；连续 2 次 MISS 自动停用技能
        val driftHost = FakeReplayHost(ScreenObservation(pkg, "NewDesign", listOf(node(0, text = "新版入口", resId = "$pkg:id/v2_entry", pkg = pkg))))
        val miss1 = PhoneSkillScriptReplay(store).replay("phone-pay-open", emptyMap(), driftHost)!!
        assertEquals(PhoneSkillScriptReplay.ReplayOutcome.NOT_FOUND, miss1.outcome)
        assertTrue(miss1.needsRelearn)
        assertTrue(miss1.handoffNotes.any { it.contains("找不到控件") })

        val miss2 = PhoneSkillScriptReplay(store).replay("phone-pay-open", emptyMap(), driftHost)!!
        assertEquals(PhoneSkillScriptReplay.ReplayOutcome.NOT_FOUND, miss2.outcome)
        assertEquals(PhoneSkillState.DISABLED, store.getRecord("phone-pay-open")!!.state)
        assertEquals(PhoneSkillDisableReason.MISSES, store.getRecord("phone-pay-open")!!.disableReason)
    }

    @Test
    fun `coordinator compiles clean exploration run and matches script on subsequent run`() {
        val store = PhoneSkillStore(tempFolder.newFolder("skills_coord"))
        val coordinator = PhoneSkillCoordinator(store)
        val pkg = "com.example.calc"
        val homeObs = ScreenObservation(pkg, "Main", listOf(node(0, text = "清除", resId = "$pkg:id/btn_clear", pkg = pkg)))
        val clearedObs = ScreenObservation(pkg, "Main", listOf(node(0, text = "已清零", resId = "$pkg:id/display_zero", pkg = pkg)))

        val draft = coordinator.onTaskFinishedWithTrace(
            session = "s1",
            goal = "清空计算器",
            packageName = pkg,
            notes = listOf("1. 打开应用", "2. 点击清除", "3. 确认已清零"),
            success = true,
            cleanRun = true,
            matchedSkills = emptyList(),
            recordedSteps = listOf(
                PhoneSkillScriptCompiler.RecordedSkillStep(PhoneAgentAction.Launch(pkg), before = null, after = homeObs),
                PhoneSkillScriptCompiler.RecordedSkillStep(PhoneAgentAction.Tap(0, 0, index = 0), resolvedNode = homeObs.nodes[0], before = homeObs, after = clearedObs),
            ),
        )
        assertNotNull(draft)
        assertTrue(store.hasScript(draft!!.name))
        assertNotNull(store.acceptDraft(draft.name))

        val matched = coordinator.findReplayableSkill(goal = "清空计算器", packageName = pkg, params = emptyMap())
        assertNotNull(matched)
        assertEquals(2, matched!!.second.steps.size)
    }
}
