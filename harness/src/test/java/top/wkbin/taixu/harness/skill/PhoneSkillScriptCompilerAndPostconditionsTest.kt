package top.wkbin.taixu.harness.skill

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
class PhoneSkillScriptCompilerAndPostconditionsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun node(
        id: Int,
        text: String = "",
        desc: String = "",
        resId: String = "",
        cls: String = "android.widget.Button",
        pkg: String = "com.example.shop",
        clickable: Boolean = true,
        editable: Boolean = false,
        bounds: Rect = Rect(100, 200, 400, 280),
    ) = GuiNode(
        id = id,
        text = text,
        contentDesc = desc,
        resourceId = resId,
        className = cls,
        packageName = pkg,
        clickable = clickable,
        scrollable = false,
        editable = editable,
        bounds = bounds,
    )

    @Test
    fun `projectSelector picks unique literal identity and rejects clipped or secret controls`() {
        val searchBox = node(0, desc = "搜索框", resId = "com.example.shop:id/search_input", editable = true, cls = "android.widget.EditText")
        val dupBtnA = node(1, text = "打开", resId = "com.example.shop:id/row_btn", bounds = Rect(100, 300, 300, 360))
        val dupBtnB = node(2, text = "打开", resId = "com.example.shop:id/row_btn", bounds = Rect(100, 400, 300, 460))
        val clippedBtn = node(3, text = "这是一个很长的商品标题…", resId = "", bounds = Rect(100, 500, 600, 560))
        val passwordInput = node(4, text = "请输入密码", resId = "com.example.shop:id/password", editable = true, cls = "android.widget.EditText")
        val payBtn = node(5, text = "确认支付", resId = "com.example.shop:id/pay_btn")

        val obs = ScreenObservation(
            packageName = "com.example.shop",
            activityName = "MainActivity",
            nodes = listOf(searchBox, dupBtnA, dupBtnB, clippedBtn, passwordInput, payBtn),
        )

        val projected = PhoneSkillPostconditions.projectSelector(searchBox, obs)
        assertNotNull(projected)
        assertEquals("com.example.shop:id/search_input", projected!!.resourceId)
        // 同屏幕 2 个“打开”+ 同 id => 歧义，拒绝投影
        assertNull(PhoneSkillPostconditions.projectSelector(dupBtnA, obs))
        // 含截断省略号“…”且无 id => 拒绝投影
        assertNull(PhoneSkillPostconditions.projectSelector(clippedBtn, obs))
        // 密码框与敏感支付确认按钮 => 拒绝投影
        assertNull(PhoneSkillPostconditions.projectSelector(passwordInput, obs))
        assertNull(PhoneSkillPostconditions.projectSelector(payBtn, obs))
    }

    @Test
    fun `compiler builds parameterized script scrubs private literals and persists cleanly`() {
        val shopPkg = "com.example.shop"
        val searchEntry = node(0, text = "搜索商品", resId = "$shopPkg:id/home_search", bounds = Rect(80, 120, 900, 200))
        val searchField = node(0, desc = "商品关键词", resId = "$shopPkg:id/query_edit", editable = true, cls = "android.widget.EditText")
        val typedQuery = "机械键盘"
        val filledField = node(0, text = typedQuery, desc = "商品关键词", resId = "$shopPkg:id/query_edit", editable = true, cls = "android.widget.EditText")
        val submitBtn = node(1, text = "搜索", resId = "$shopPkg:id/search_go_btn", clickable = true)
        val resultBanner = node(0, text = "共找到 12 件", resId = "$shopPkg:id/result_count", clickable = false)

        val homeObs = ScreenObservation(shopPkg, "Home", listOf(searchEntry))
        val inputObs = ScreenObservation(shopPkg, "Search", listOf(searchField))
        val typedObs = ScreenObservation(shopPkg, "Search", listOf(filledField, submitBtn))
        val resultObs = ScreenObservation(shopPkg, "Results", listOf(resultBanner))

        val trace = listOf(
            PhoneSkillScriptCompiler.RecordedSkillStep(
                action = PhoneAgentAction.Launch(shopPkg),
                before = null,
                after = homeObs,
            ),
            PhoneSkillScriptCompiler.RecordedSkillStep(
                action = PhoneAgentAction.Tap(0, 0, index = 0),
                resolvedNode = searchEntry,
                before = homeObs,
                after = inputObs,
            ),
            PhoneSkillScriptCompiler.RecordedSkillStep(
                action = PhoneAgentAction.Type(typedQuery, index = 0),
                resolvedNode = searchField,
                before = inputObs,
                after = typedObs,
            ),
            PhoneSkillScriptCompiler.RecordedSkillStep(
                action = PhoneAgentAction.Tap(0, 0, index = 1),
                resolvedNode = submitBtn,
                before = typedObs,
                after = resultObs,
            ),
        )

        val compiled = PhoneSkillScriptCompiler.compile(trace, cleanRun = true, appPackages = listOf(shopPkg))
        assertTrue("Expected Ready but got $compiled", compiled is PhoneSkillScriptCompiler.CompileResult.Ready)
        val script = (compiled as PhoneSkillScriptCompiler.CompileResult.Ready).script
        assertEquals(1, script.parameters.size)
        assertEquals("input_1", script.parameters.single().name)
        assertEquals("商品关键词", script.parameters.single().label)

        // 确保脚本 JSON 内不含真实输入私密字符串
        val rawJson = PhoneSkillScript.JSON.encodeToString(PhoneSkillScript.serializer(), script)
        assertFalse(rawJson.contains(typedQuery))

        // 重命名参数并按严格参数绑定生成可执行 Plan
        val renamed = script.renameParameter("input_1", "keyword")
        val plan = renamed.bind("phone-shop-search", mapOf("keyword" to "蓝牙鼠标"))
        val typeStep = plan.steps[2]
        assertEquals("蓝牙鼠标", typeStep.boundText)
        assertThrows(IllegalArgumentException::class.java) {
            renamed.bind("phone-shop-search", emptyMap())
        }

        // 持久化读写往返校验
        val store = PhoneSkillStore(tempFolder.newFolder("skills"))
        val savedRec = PhoneSkillRecord(
            name = "phone-shop-search",
            displayName = "搜索商品",
            description = "打开商城搜索商品",
            whenToUse = "搜索商品",
            apps = listOf(shopPkg),
        )
        assertTrue(store.saveDraft(savedRec, """
            ## 入口
            打开商城。
            ## 步骤
            - 点击搜索框
            ## 容易出错的地方
            - 等待页面加载
            ## 怎样算办成
            显示搜索结果
            ## 什么时候停下交给你
            涉及支付时交给你
        """.trimIndent()).isSuccess)
        assertTrue(store.saveScript("phone-shop-search", renamed).isSuccess)
        val reloaded = store.readScript("phone-shop-search")
        assertEquals(renamed, reloaded)
    }

    @Test
    fun `compiler rejects secret actions dirty runs and private-leaking selectors`() {
        val pkg = "com.example.shop"
        val obs = ScreenObservation(pkg, "A", listOf(node(0, text = "my-secret-query", resId = "")))
        val after = ScreenObservation(pkg, "B", listOf(node(0, text = "完成", resId = "$pkg:id/done")))

        val dirty = PhoneSkillScriptCompiler.compile(
            listOf(PhoneSkillScriptCompiler.RecordedSkillStep(PhoneAgentAction.Launch(pkg), after = after)),
            cleanRun = false,
        )
        assertEquals(
            PhoneSkillScriptCompiler.CompileRejectReason.NOT_CLEAN_RUN,
            (dirty as PhoneSkillScriptCompiler.CompileResult.Rejected).reason,
        )

        val secret = PhoneSkillScriptCompiler.compile(
            listOf(PhoneSkillScriptCompiler.RecordedSkillStep(PhoneAgentAction.TypeSecret("pin"), after = after)),
            cleanRun = true,
        )
        assertEquals(
            PhoneSkillScriptCompiler.CompileRejectReason.SECRET_ACTION_PRESENT,
            (secret as PhoneSkillScriptCompiler.CompileResult.Rejected).reason,
        )

        val beforeType = ScreenObservation(pkg, "A", listOf(node(0, desc = "输入框", resId = "", editable = true, cls = "android.widget.EditText")))
        val leak = PhoneSkillScriptCompiler.compile(
            listOf(
                PhoneSkillScriptCompiler.RecordedSkillStep(PhoneAgentAction.Type("my-secret-query"), before = beforeType, after = obs),
                PhoneSkillScriptCompiler.RecordedSkillStep(
                    PhoneAgentAction.Tap(0, 0, index = 0),
                    resolvedNode = obs.nodes[0],
                    before = obs,
                    after = after,
                ),
            ),
            cleanRun = true,
        )
        assertEquals(
            PhoneSkillScriptCompiler.CompileRejectReason.PRIVATE_LITERAL_LEAK,
            (leak as PhoneSkillScriptCompiler.CompileResult.Rejected).reason,
        )
    }
}
