package top.wkbin.taixu.harness.plan

import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.harness.PhoneAgentAction
import top.wkbin.taixu.harness.PhoneAgentTurnParser
import top.wkbin.taixu.runtime.gui.GuiAutoDismissFinder
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiSafetyRules
import top.wkbin.taixu.runtime.gui.ScreenObservation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhonePlanInterpreterTest {

    private fun node(
        id: Int,
        text: String = "",
        resId: String = "",
        bounds: Rect = Rect(10, id * 100 + 10, 300, id * 100 + 80),
        clickable: Boolean = true,
        editable: Boolean = false,
    ) = GuiNode(
        id = id,
        text = text,
        contentDesc = "",
        resourceId = resId,
        className = if (editable) "android.widget.EditText" else "android.widget.Button",
        packageName = "com.example.shop",
        clickable = clickable,
        scrollable = false,
        editable = editable,
        bounds = bounds,
    )

    @Test
    fun `parses valid multi-step plan with add_memory and rejects malformed plans`() {
        val raw = """
            <think>进入搜索页输入关键词并等待结果</think>
            <add_memory>记住商品名</add_memory>
            <plan>
            do(action="Tap", text="搜索")
            do(action="WaitFor", id="search_input", timeout_ms=3000)
            do(action="Type", id="search_input", text="Mechanical Keyboard")
            do(action="Tap", text="确定")
            do(action="WaitFor", gone_text="加载中", text="商品列表", timeout_ms=4000)
            do(action="Assert", pkg="com.example.shop")
            </plan>
        """.trimIndent()

        val turn = PhoneAgentTurnParser.parse(raw)
        assertNotNull(turn)
        assertEquals(listOf("记住商品名"), turn!!.addedMemory)
        val parsedPlan = requireNotNull(turn.plan)
        assertEquals(6, parsedPlan.steps.size)
        assertTrue(parsedPlan.steps[1] is PhonePlanStep.WaitFor)

        // Nested add_memory inside <plan> must be rejected
        val invalidNested = """<plan><add_memory>leak</add_memory>do(action="Back")</plan>"""
        assertNull(PhoneAgentTurnParser.parse(invalidNested))

        // Mixed <answer> and <plan> must be rejected
        val mixed = """<answer>do(action="Back")</answer><plan>do(action="Home")</plan>"""
        assertNull(PhoneAgentTurnParser.parse(mixed))

        // Over 8 steps must be rejected
        val tooLong = "<plan>\n" + List(9) { """do(action="Back")""" }.joinToString("\n") + "\n</plan>"
        assertNull(PhoneAgentTurnParser.parse(tooLong))
    }

    @Test
    fun `condition evaluator implements three-valued logic without treating null as gone`() {
        val goneCond = PhonePlanCondition.NodeGone(PhoneSelector(textContains = "加载中"))
        assertEquals(ConditionCheck.UNKNOWN, PhoneConditionEvaluator.evaluate(goneCond, null))

        val emptyTree = ScreenObservation("com.example.shop", "Main", emptyList())
        assertEquals(ConditionCheck.UNKNOWN, PhoneConditionEvaluator.evaluate(goneCond, emptyTree))

        val loadedTree = ScreenObservation("com.example.shop", "Main", listOf(node(0, "完成")))
        assertEquals(ConditionCheck.MET, PhoneConditionEvaluator.evaluate(goneCond, loadedTree))
        assertEquals(
            ConditionCheck.MET,
            PhoneConditionEvaluator.evaluate(
                PhonePlanCondition.AllOf(listOf(PhonePlanCondition.PackageIs("com.example.shop"), goneCond)),
                loadedTree,
            ),
        )
    }

    @Test
    fun `interpreter executes multi-step tap waitfor type and assert while recording skill steps`() = runBlocking {
        var now = 0L
        var stage = 0
        var typedText = ""
        val events = mutableListOf<String>()

        fun currentObs(): ScreenObservation = when (stage) {
            0 -> ScreenObservation("com.example.shop", "Home", listOf(node(0, "搜索", "com.example.shop:id/btn_search")))
            1 -> ScreenObservation("com.example.shop", "SearchLoading", listOf(node(0, "加载中", "com.example.shop:id/spinner", clickable = false)))
            2 -> ScreenObservation("com.example.shop", "SearchReady", listOf(node(0, "", "com.example.shop:id/edit_query", editable = true), node(1, "提交", "com.example.shop:id/btn_submit")))
            else -> ScreenObservation("com.example.shop", "Results", listOf(node(0, "搜索结果：$typedText", "com.example.shop:id/tv_result", clickable = false)))
        }

        val host = object : PhonePlanHost {
            override val ownPackageName: String = "top.wkbin.taixu"
            override suspend fun observe(): Pair<ScreenObservation?, Pair<Int, Int>?> {
                if (stage == 1) stage = 2
                return currentObs() to (1080 to 2400)
            }
            override suspend fun tapPixels(x: Int, y: Int, doubleTap: Boolean, longPress: Boolean): Pair<Boolean, String> {
                events += "tap($x,$y)"
                when {
                    stage == 0 -> stage = 1
                    stage == 2 && y > 100 -> stage = 3
                }
                return true to "ok"
            }
            override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int) = true to "ok"
            override suspend fun setText(text: String): Pair<Boolean, String> {
                typedText = text
                events += "type($text)"
                return true to "ok"
            }
            override suspend fun typeSecret(secretId: String) = true to "ok"
            override suspend fun pressKey(key: String) = true to "ok"
            override suspend fun launchApp(app: String) = true to "ok"
            override suspend fun dismissPopup(observation: ScreenObservation?, displayHeight: Int) =
                observation?.let { GuiAutoDismissFinder.findCandidate(it, ownPackageName, displayHeight)?.node }
            override suspend fun delayMs(ms: Long) { now += ms }
            override fun isSafeToContinue(): Boolean = true
            override fun isProtectedPage(observation: ScreenObservation, displayHeight: Int): String? = null
        }

        val plan = PhonePlanParser.parse(
            """
            <plan>
            do(action="Tap", text="搜索")
            do(action="WaitFor", gone_text="加载中", id="edit_query", timeout_ms=2000)
            do(action="Type", id="edit_query", text="Milk")
            do(action="Tap", text="提交")
            do(action="Assert", text_contains="Milk")
            </plan>
            """.trimIndent(),
        )!!

        val result = PhonePlanInterpreter(host, clockMs = { now }).execute(plan, budgetMs = 15_000L)
        assertEquals(PhonePlanStatus.COMPLETED, result.status)
        assertEquals(5, result.completedSteps)
        assertEquals("Milk", typedText)
        assertTrue(result.recordedSteps.any { (it.action as? PhoneAgentAction.Type)?.text == "Milk" })
    }

    @Test
    fun `interpreter blocks protected pages and rejects ambiguous selectors`() = runBlocking {
        val protectedObs = ScreenObservation(
            packageName = "com.android.permissioncontroller",
            activityName = "GrantPermissionsActivity",
            nodes = listOf(node(0, "始终允许", "btn_allow")),
        )
        val ambiguousObs = ScreenObservation(
            packageName = "com.example.shop",
            activityName = "List",
            nodes = listOf(
                node(0, "加入购物车", "btn_cart_1"),
                node(1, "加入购物车", "btn_cart_2"),
            ),
        )

        var activeObs = protectedObs
        val host = object : PhonePlanHost {
            override val ownPackageName = "top.wkbin.taixu"
            override suspend fun observe() = activeObs to (1080 to 2400)
            override suspend fun tapPixels(x: Int, y: Int, doubleTap: Boolean, longPress: Boolean) = true to "ok"
            override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int) = true to "ok"
            override suspend fun setText(text: String) = true to "ok"
            override suspend fun typeSecret(secretId: String) = true to "ok"
            override suspend fun pressKey(key: String) = true to "ok"
            override suspend fun launchApp(app: String) = true to "ok"
            override suspend fun dismissPopup(observation: ScreenObservation?, displayHeight: Int): GuiNode? = null
            override suspend fun delayMs(ms: Long) = Unit
            override fun isSafeToContinue() = true
            override fun isProtectedPage(observation: ScreenObservation, displayHeight: Int): String? {
                val titles = GuiSafetyRules.extractTopTitles(observation.nodes, displayHeight)
                return if (GuiSafetyRules.isProtectedPage(observation.packageName, titles)) "blocked" else null
            }
        }

        val tapPlan = PhonePlan(listOf(PhonePlanStep.TapTarget(PhoneSelector(textContains = "允许"))))
        val blockedResult = PhonePlanInterpreter(host, clockMs = { 0L }).execute(tapPlan)
        assertEquals(PhonePlanStatus.SAFETY_BLOCKED, blockedResult.status)

        activeObs = ambiguousObs
        val ambigPlan = PhonePlan(listOf(PhonePlanStep.TapTarget(PhoneSelector(text = "加入购物车"))))
        val ambigResult = PhonePlanInterpreter(host, clockMs = { 0L }).execute(ambigPlan)
        assertEquals(PhonePlanStatus.TARGET_AMBIGUOUS, ambigResult.status)
    }
}
