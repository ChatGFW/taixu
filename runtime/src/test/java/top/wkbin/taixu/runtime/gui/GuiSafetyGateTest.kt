package top.wkbin.taixu.runtime.gui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuiSafetyGateTest {

    @Test
    fun blocksProtectedPackagesAndSensitiveSettingsSubPages() {
        assertTrue(GuiSafetyRules.isProtectedPage("com.android.permissioncontroller", emptyList()))
        assertTrue(GuiSafetyRules.isProtectedPage("com.android.settings", listOf("无障碍")))
        assertFalse(GuiSafetyRules.isProtectedPage("com.android.settings", listOf("WLAN", "蓝牙")))

        val scrollNode = GuiNode(
            id = 1,
            text = "安全与隐私",
            contentDesc = "",
            resourceId = "",
            className = "android.widget.TextView",
            packageName = "com.android.settings",
            clickable = true,
            scrollable = true,
            editable = false,
            bounds = Rect(0, 100, 1080, 200),
        )
        val headerNode = GuiNode(
            id = 2,
            text = "设置",
            contentDesc = "",
            resourceId = "",
            className = "android.widget.TextView",
            packageName = "com.android.settings",
            clickable = false,
            scrollable = false,
            editable = false,
            bounds = Rect(40, 80, 400, 160),
        )
        val titles = GuiSafetyRules.extractTopTitles(listOf(scrollNode, headerNode), screenHeight = 2400)
        assertEquals(listOf("设置"), titles)
    }

    @Test
    fun enforcesSecretFieldMaskingOwnAppLockAndConfirmModes() {
        val gate = GuiSafetyGate("top.wkbin.taixu", initialMode = GuiSafetyMode.ASK)
        gate.recordObservation(
            ScreenObservation(
                packageName = "com.example.bank",
                activityName = ".LoginActivity",
                nodes = listOf(
                    GuiNode(
                        id = 1,
                        text = "请输入支付密码",
                        contentDesc = "",
                        resourceId = "pwd_input",
                        className = "android.widget.EditText",
                        packageName = "com.example.bank",
                        clickable = true,
                        scrollable = false,
                        editable = true,
                        bounds = Rect(100, 500, 900, 620),
                    ),
                    GuiNode(
                        id = 2,
                        text = "确认支付",
                        contentDesc = "",
                        resourceId = "btn_pay",
                        className = "android.widget.Button",
                        packageName = "com.example.bank",
                        clickable = true,
                        scrollable = false,
                        editable = false,
                        bounds = Rect(100, 700, 900, 820),
                    ),
                ),
            ),
        )

        val pasteVerdict = gate.evaluateAction(GuiPrimitive.PasteText("123456"))
        assertEquals(GuiSafetyVerdictKind.BLOCK_SECRET_FIELD, pasteVerdict.kind)
        assertEquals(GuiSafetyRules.SECRET_MASK, gate.maskTextIfSecret("123456"))

        val tapVerdict = gate.evaluateAction(GuiPrimitive.Tap(500, 760))
        assertEquals(GuiSafetyVerdictKind.REQUIRE_CONFIRM, tapVerdict.kind)
        assertEquals("确认支付", tapVerdict.matchedTerm)

        assertFalse(gate.configure(newUnlocks = GuiSafetyUnlocks(allowSecretFields = true), taskBusy = true))
        assertEquals(GuiSafetyVerdictKind.BLOCK_OWN_APP, gate.evaluateTargetPackage("top.wkbin.taixu").kind)
    }

    @Test
    fun interactiveConfirmHandlesAllowOnceAllowRoundDenyAndNeverPromptsForHardBlocks() = runBlocking {
        val screen = ScreenObservation(
            packageName = "com.example.shop",
            activityName = ".PayActivity",
            nodes = listOf(
                GuiNode(
                    id = 1,
                    text = "立即支付",
                    contentDesc = "",
                    resourceId = "btn_submit",
                    className = "android.widget.Button",
                    packageName = "com.example.shop",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(100, 700, 900, 820),
                ),
                GuiNode(
                    id = 2,
                    text = "支付密码",
                    contentDesc = "",
                    resourceId = "password",
                    className = "android.widget.EditText",
                    packageName = "com.example.shop",
                    clickable = true,
                    scrollable = false,
                    editable = true,
                    bounds = Rect(100, 500, 900, 620),
                ),
            ),
        )

        val askGate = GuiSafetyGate("top.wkbin.taixu", initialMode = GuiSafetyMode.ASK)
        askGate.recordObservation(screen)
        var prompts = 0
        val hardBlock = askGate.evaluateAndConfirm(
            GuiPrimitive.PasteText("secret"),
            object : GuiConfirmPrompter {
                override suspend fun requestConfirmation(
                    verdict: GuiSafetyVerdict,
                    packageName: String?,
                    allowRound: Boolean,
                ): GuiConfirmDecision {
                    prompts++
                    return GuiConfirmDecision.ALLOW_ONCE
                }
            },
        )
        assertEquals(GuiSafetyVerdictKind.BLOCK_SECRET_FIELD, hardBlock.kind)
        assertEquals(0, prompts)

        val denied = askGate.evaluateAndConfirm(
            GuiPrimitive.Tap(400, 760),
            object : GuiConfirmPrompter {
                override suspend fun requestConfirmation(
                    verdict: GuiSafetyVerdict,
                    packageName: String?,
                    allowRound: Boolean,
                ): GuiConfirmDecision {
                    assertFalse(allowRound)
                    return GuiConfirmDecision.DENY
                }
            },
        )
        assertFalse(denied.allowed)
        assertTrue(denied.reason?.contains("用户拒绝") == true)

        val allowOnce = askGate.evaluateAndConfirm(
            GuiPrimitive.Tap(400, 760),
            object : GuiConfirmPrompter {
                override suspend fun requestConfirmation(
                    verdict: GuiSafetyVerdict,
                    packageName: String?,
                    allowRound: Boolean,
                ): GuiConfirmDecision = GuiConfirmDecision.ALLOW_ONCE
            },
        )
        assertTrue(allowOnce.allowed)
        assertEquals(GuiSafetyVerdictKind.REQUIRE_CONFIRM, askGate.evaluateAction(GuiPrimitive.Tap(400, 760)).kind)

        val taskGate = GuiSafetyGate("top.wkbin.taixu", initialMode = GuiSafetyMode.TASK)
        taskGate.recordObservation(screen)
        var taskPrompts = 0
        val prompter = object : GuiConfirmPrompter {
            override suspend fun requestConfirmation(
                verdict: GuiSafetyVerdict,
                packageName: String?,
                allowRound: Boolean,
            ): GuiConfirmDecision {
                taskPrompts++
                assertTrue(allowRound)
                return GuiConfirmDecision.ALLOW_ROUND
            }
        }
        assertTrue(taskGate.evaluateAndConfirm(GuiPrimitive.Tap(400, 760), prompter).allowed)
        assertTrue(taskGate.evaluateAndConfirm(GuiPrimitive.Tap(400, 760), prompter).allowed)
        assertEquals(1, taskPrompts)
    }

    @Test
    fun marksSensitiveClipboardExtraAndClearsSecretClip() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(GuiSafetyRules.SECRET_MASK, GuiClipboardHelper.previewForResult("my-otp-99", secret = true))
        assertEquals("hello", GuiClipboardHelper.previewForResult("hello", secret = false))

        assertTrue(GuiClipboardHelper.writeClip(context, "my-otp-99", secret = true))
        val clip = clipboard.primaryClip
        assertEquals(true, clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

        assertTrue(GuiClipboardHelper.clearClip(context))
        val clearedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertEquals("", clearedText)
    }
}
