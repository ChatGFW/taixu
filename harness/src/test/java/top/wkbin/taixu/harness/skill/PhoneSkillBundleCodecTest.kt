package top.wkbin.taixu.harness.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneSkillBundleCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `bundle export and import preserves script while forcing DRAFT and rejecting tampered payloads`() {
        val srcStore = PhoneSkillStore(tempFolder.newFolder("src_skills"))
        val pkg = "com.example.mail"
        val body = """
            ## 入口
            打开 $pkg。
            ## 步骤
            - 点击撰写邮件
            ## 容易出错的地方
            - 页面未就绪前不点击
            ## 怎样算办成
            标题输入框已出现
            ## 什么时候停下交给你
            涉及登录授权时立即交还人工
        """.trimIndent()
        val rec = PhoneSkillRecord(
            name = "phone-mail-compose",
            displayName = "新建邮件草稿",
            description = "打开邮件并进入撰写页面",
            whenToUse = "在邮件里新建草稿",
            apps = listOf(pkg),
            state = PhoneSkillState.DRAFT,
        )
        assertTrue(srcStore.saveDraft(rec, body).isSuccess)
        assertNotNull(srcStore.acceptDraft(rec.name))
        srcStore.recordOutcome(rec.name, PhoneSkillOutcome.OK)

        val script = PhoneSkillScript(
            steps = listOf(
                SkillScriptStep(
                    action = SkillStepAction.Tap(SkillSelector(text = "写邮件", resourceId = "$pkg:id/compose", packageName = pkg)),
                    expect = SkillPostcondition.ScreenChanged,
                ),
            ),
            apps = listOf(SkillAppFingerprint(pkg, versionCode = 42L)),
        )
        assertTrue(srcStore.saveScript(rec.name, script).isSuccess)

        val exportedJson = PhoneSkillBundleCodec.exportJson(srcStore).getOrThrow()

        // 1. 导入到目标商店时，必须降级为 DRAFT 且保留 script.json 与 versionCode 指纹
        val dstStore = PhoneSkillStore(tempFolder.newFolder("dst_skills"))
        val report = PhoneSkillBundleCodec.importJson(dstStore, exportedJson).getOrThrow()
        assertEquals(listOf("phone-mail-compose"), report.importedNames)
        assertTrue(report.skipped.isEmpty())

        val importedRec = dstStore.getRecord("phone-mail-compose")
        assertNotNull(importedRec)
        assertEquals(PhoneSkillState.DRAFT, importedRec!!.state)
        assertEquals(0, importedRec.successCount)
        val importedScript = dstStore.readScript("phone-mail-compose")
        assertNotNull(importedScript)
        assertEquals(42L, importedScript!!.apps.single().versionCode)

        // 2. 包含敏感词密码/otp 的恶意条目导入时被校验拒绝并记入 skipped
        val secretBundle = exportedJson.replace("标题输入框已出现", "输入支付密码或验证码并继续")
        val dst2 = PhoneSkillStore(tempFolder.newFolder("dst_secret"))
        val rejectedReport = PhoneSkillBundleCodec.importJson(dst2, secretBundle).getOrThrow()
        assertTrue(rejectedReport.importedNames.isEmpty())
        assertEquals(1, rejectedReport.skipped.size)
    }

    @Test
    fun `registry fallback supplies version resolver when coordinator omits explicit one`() {
        val store = PhoneSkillStore(tempFolder.newFolder("reg_skills"))
        val previous = PhoneAppVersionResolverRegistry.defaultResolver
        try {
            PhoneAppVersionResolverRegistry.defaultResolver = PhoneAppVersionResolver { pkg ->
                if (pkg == "com.example.shop") 999L else null
            }
            val coordinator = PhoneSkillCoordinator(store)
            val body = """
                ## 入口
                打开商城
                ## 步骤
                - 打开商品页
                - 浏览商品详情
                - 返回列表页
                ## 容易出错的地方
                - 加载超时
                ## 怎样算办成
                展示商品页
                ## 什么时候停下交给你
                付款时交还
            """.trimIndent()
            val saved = coordinator.onTaskFinishedWithTrace(
                session = "s1",
                goal = "浏览商城商品",
                packageName = "com.example.shop",
                notes = listOf("1. 启动", "2. 打开", "3. 完成"),
                success = true,
                cleanRun = true,
                matchedSkills = emptyList(),
                recordedSteps = listOf(
                    PhoneSkillScriptCompiler.RecordedSkillStep(
                        top.wkbin.taixu.harness.PhoneAgentAction.Launch("com.example.shop"),
                        before = null,
                        after = top.wkbin.taixu.runtime.gui.ScreenObservation("com.example.shop", "Main", emptyList()),
                    ),
                ),
            )
            assertNotNull(saved)
            val script = store.readScript(saved!!.name)
            assertNotNull(script)
            assertEquals(999L, script!!.apps.single().versionCode)
        } finally {
            PhoneAppVersionResolverRegistry.defaultResolver = previous
        }
    }
}
