package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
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
}
