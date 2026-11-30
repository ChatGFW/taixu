package top.wkbin.taixu.harness.skill

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneSkillLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validBody = """
        ## 入口
        打开 com.tencent.mm 首页。
        ## 步骤
        1. 点击「张三」发送 "hello world" 转账 ¥100 或联系 13800138000，访问 https://example.com 。
        ## 容易出错的地方
        - 列表未加载完不要盲点。
        ## 怎样算办成
        聊天窗口出现成功发送状态。
        ## 什么时候停下交给你
        遇到支付或确认弹窗时交由用户确认。
    """.trimIndent()

    @Test
    fun sanitizerMasksPiiWhilePreservingAllowedPackageNames() {
        val sanitized = PhoneSkillSanitizer.sanitize(validBody, allowedPackages = setOf("com.tencent.mm"))
        assertTrue(sanitized.contains("com.tencent.mm"))
        assertTrue(sanitized.contains("<参数>"))
        assertFalse(sanitized.contains("https://example.com"))
        assertFalse(sanitized.contains("13800138000"))
        assertFalse(sanitized.contains("hello world"))
    }

    @Test
    fun validatorRejectsMissingSectionAndSecretFieldReferences() {
        assertTrue(PhoneSkillValidator.validate("phone-send-msg", validBody).valid)
        assertFalse(PhoneSkillValidator.validate("bad_name", validBody).valid)
        assertFalse(PhoneSkillValidator.validate("phone-send-msg", "## 入口\n只有一节").valid)
        assertFalse(
            PhoneSkillValidator.validate(
                "phone-send-msg",
                validBody.replace("发送", "输入支付密码"),
            ).valid,
        )
    }

    @Test
    fun stateMachineAndStoreFollowTrialTrustedAutoDisableAndArchive() {
        val store = PhoneSkillStore(File(tempFolder.root, "phone-skills"))
        val draft = PhoneSkillRecord(
            name = "phone-wechat-msg",
            displayName = "微信发消息",
            description = "打开微信并发送消息",
            whenToUse = "微信发消息",
            apps = listOf("com.tencent.mm"),
            state = PhoneSkillState.DRAFT,
        )
        assertTrue(store.saveDraft(draft, validBody, nowMs = 100L).isSuccess)
        val trial = store.acceptDraft("phone-wechat-msg", nowMs = 200L)
        assertEquals(PhoneSkillState.TRIAL, trial?.state)

        val trusted = store.recordOutcome("phone-wechat-msg", PhoneSkillOutcome.OK, nowMs = 300L)
        assertEquals(PhoneSkillState.TRUSTED, trusted?.state)

        // VOID 不计入失败窗口
        val afterVoid = store.recordOutcome("phone-wechat-msg", PhoneSkillOutcome.VOID, nowMs = 400L)
        assertEquals(PhoneSkillState.TRUSTED, afterVoid?.state)

        val miss1 = store.recordOutcome("phone-wechat-msg", PhoneSkillOutcome.MISS, nowMs = 500L)
        assertEquals(PhoneSkillState.TRUSTED, miss1?.state)

        val miss2 = store.recordOutcome("phone-wechat-msg", PhoneSkillOutcome.MISS, nowMs = 600L)
        assertEquals(PhoneSkillState.DISABLED, miss2?.state)
        assertEquals(PhoneSkillDisableReason.MISSES, miss2?.disableReason)

        val restored = store.restore("phone-wechat-msg", nowMs = 700L)
        assertEquals(PhoneSkillState.TRUSTED, restored?.state)

        val matched = store.matchForTask("用微信发一条消息", "com.tencent.mm")
        assertEquals(1, matched.size)
        assertNotNull(store.readBody("phone-wechat-msg"))

        repeat(6) { idx ->
            store.saveDraft(draft, validBody, nowMs = 1_000L + idx)
        }
        assertEquals(5, store.listArchivedVersions("phone-wechat-msg").size)
    }

    @Test
    fun coordinatorDistillsCleanRunAndRecordsVoidAndMiss() {
        val store = PhoneSkillStore(File(tempFolder.root, "coord-skills"))
        val seed = PhoneSkillRecord(
            name = "phone-wechat-seed",
            displayName = "微信聊天",
            description = "打开微信发消息",
            whenToUse = "微信发消息",
            apps = listOf("com.tencent.mm"),
            state = PhoneSkillState.DRAFT,
        )
        assertTrue(store.saveDraft(seed, validBody, nowMs = 100L).isSuccess)
        val trial = store.acceptDraft("phone-wechat-seed", nowMs = 200L)!!
        val coordinator = PhoneSkillCoordinator(store)

        val (matched, hints) = coordinator.findPromptHints("微信发消息", "com.tencent.mm")
        assertEquals(listOf(trial.name), matched.map { it.name })
        assertNotNull(hints)

        val created = coordinator.onTaskFinished(
            session = "s1",
            goal = "打开微信发条测试消息",
            packageName = "com.tencent.mm",
            notes = listOf("1. 打开微信", "2. 点击搜索", "3. 点击发送"),
            success = true,
            cleanRun = true,
            matchedSkills = matched,
        )
        assertNotNull(created)
        assertEquals(PhoneSkillState.DRAFT, created?.state)
        assertEquals(1, store.getRecord(trial.name)?.successCount)
        assertEquals(PhoneSkillState.TRUSTED, store.getRecord(trial.name)?.state)

        coordinator.onTaskFinished(
            session = "s2",
            goal = "再次发送",
            packageName = "com.tencent.mm",
            notes = emptyList(),
            success = false,
            cleanRun = false,
            matchedSkills = matched,
            modelOrNetworkFailure = true,
        )
        assertEquals(1, store.getRecord(trial.name)?.voidCount)
        assertEquals(0, store.getRecord(trial.name)?.missCount)

        assertTrue(store.delete(trial.name))
        assertEquals(listOf(created!!.name), store.listAll().map { it.name })
    }
}
