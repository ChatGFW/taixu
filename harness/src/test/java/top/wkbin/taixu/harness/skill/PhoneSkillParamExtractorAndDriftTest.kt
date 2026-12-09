package top.wkbin.taixu.harness.skill

import android.graphics.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneSkillParamExtractorAndDriftTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleSkill(
        displayName: String = "商城搜商品",
        whenToUse: String = "在商城首页搜索指定商品关键词",
        pkg: String = "com.example.shop",
    ) = PhoneSkillRecord(
        name = "phone-shop-search-1",
        displayName = displayName,
        description = "在商城搜索商品并展示列表",
        whenToUse = whenToUse,
        apps = listOf(pkg),
        state = PhoneSkillState.TRIAL,
    )

    private fun singleParamScript(
        paramName: String = "query",
        label: String = "关键词",
        pkg: String = "com.example.shop",
        versionCode: Long? = null,
    ) = PhoneSkillScript(
        parameters = listOf(SkillScriptParameter(paramName, label)),
        steps = listOf(
            SkillScriptStep(
                action = SkillStepAction.TypeText(
                    selector = SkillSelector(resourceId = "$pkg:id/search_input", packageName = pkg),
                    paramName = paramName,
                ),
                expect = SkillPostcondition.ScreenChanged,
            ),
        ),
        apps = listOf(SkillAppFingerprint(pkg, versionCode = versionCode)),
    )

    @Test
    fun `extracts keyed quoted and verb-tail params and blocks missing or secret args`() {
        val skill = sampleSkill()
        val script = singleParamScript()

        // 1. 显式 key=value / key：value
        val keyed = PhoneSkillParamExtractor.extract(skill, script, "帮我商城搜商品 query=蓝牙耳机")
        assertNotNull(keyed)
        assertEquals(mapOf("query" to "蓝牙耳机"), keyed!!.params)

        // 2. 中文引号抽取
        val quoted = PhoneSkillParamExtractor.extract(skill, script, "用商城搜商品搜「机械键盘」")
        assertNotNull(quoted)
        assertEquals(mapOf("query" to "机械键盘"), quoted!!.params)

        // 3. 单参动词后缀抽取
        val tail = PhoneSkillParamExtractor.extract(skill, script, "在商城搜商品搜索降噪耳机")
        assertNotNull(tail)
        assertEquals(mapOf("query" to "降噪耳机"), tail!!.params)

        // 4. 无法抽取必填参数时拒绝回放
        assertNull(PhoneSkillParamExtractor.extract(skill, script, "打开商城搜商品"))

        // 5. 包含敏感字段的值不进入确定性脚本
        assertNull(PhoneSkillParamExtractor.extract(skill, script, "商城搜商品 query=otp_code"))
    }

    @Test
    fun `coordinator matches parameterized goal renames param and detects app version drift`() = runBlocking {
        val store = PhoneSkillStore(tempFolder.newFolder("skills"))
        val pkg = "com.example.shop"
        val validBody = """
            ## 入口
            打开首页
            ## 步骤
            - 输入搜索词
            ## 容易出错的地方
            - 等待输入框就绪
            ## 怎样算办成
            搜索结果展示
            ## 什么时候停下交给你
            需要登录验证时停下
        """.trimIndent()
        val record = sampleSkill(pkg = pkg).copy(state = PhoneSkillState.DRAFT)
        store.saveDraft(record, validBody).getOrThrow()
        assertNotNull(store.acceptDraft(record.name))

        val script = singleParamScript(versionCode = 100L)
        store.saveScript(record.name, script).getOrThrow()

        // 参数重命名并校验持久化生效
        val renamed = store.renameScriptParameter(record.name, "query", "keyword").getOrThrow()
        assertEquals("keyword", renamed.parameters.single().name)
        assertEquals("keyword", (renamed.steps.single().action as SkillStepAction.TypeText).paramName)

        // 模拟应用升级 100 -> 108，Coordinator 能从自然语言抽取 keyword 并在回放报告附带版本漂移提示
        val resolver = PhoneAppVersionResolver { requestedPkg -> if (requestedPkg == pkg) 108L else null }
        val coordinator = PhoneSkillCoordinator(store, versionResolver = resolver)
        val match = coordinator.findReplayableMatch("请用商城搜商品搜索「USB4扩展坞」", pkg)
        assertNotNull(match)
        assertEquals(mapOf("keyword" to "USB4扩展坞"), match!!.params)

        val beforeScreen = ScreenObservation(
            pkg,
            "Home",
            listOf(
                GuiNode(
                    id = 0,
                    text = "",
                    contentDesc = "搜索框",
                    resourceId = "$pkg:id/search_input",
                    className = "android.widget.EditText",
                    packageName = pkg,
                    clickable = true,
                    scrollable = false,
                    editable = true,
                    bounds = Rect(100, 100, 800, 200),
                ),
            ),
        )
        val afterScreen = ScreenObservation(
            pkg,
            "Result",
            listOf(
                GuiNode(
                    id = 0,
                    text = "结果列表",
                    contentDesc = "",
                    resourceId = "$pkg:id/result_list",
                    className = "androidx.recyclerview.widget.RecyclerView",
                    packageName = pkg,
                    clickable = false,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(0, 220, 1080, 1800),
                ),
            ),
        )
        var screen = beforeScreen
        val host = object : PhoneSkillScriptReplay.SkillReplayHost {
            override suspend fun observeScreen() = screen to (1080 to 2400)
            override suspend fun launchApp(packageName: String) = true
            override suspend fun tapPixels(x: Int, y: Int, longPress: Boolean, doubleTap: Boolean) = true to "ok"
            override suspend fun swipeRelative(x1: Int, y1: Int, x2: Int, y2: Int) = true to "ok"
            override suspend fun setText(text: String): Pair<Boolean, String> {
                assertEquals("USB4扩展坞", text)
                screen = afterScreen
                return true to "ok"
            }
            override suspend fun pressKey(key: String) = true to "ok"
            override suspend fun waitMs(ms: Long) = Unit
        }

        val report = coordinator.scriptReplay.replay(match.skill.name, match.params, host)
        assertNotNull(report)
        assertEquals(PhoneSkillScriptReplay.ReplayOutcome.DONE, report!!.outcome)
        assertEquals(1, report.appVersionDrifts.size)
        assertEquals(108L, report.appVersionDrifts.single().currentVersionCode)
        assertTrue(report.handoffNotes.any { it.contains("100") && it.contains("108") })
    }
}
