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
class AccessibilityNodeTreeFormatTest {
    @Test
    fun `formats indexed nodes in 0-1000 coordinates and redacts sensitive tokens`() {
        val observation = ScreenObservation(
            packageName = "com.example.mail",
            activityName = ".LoginActivity",
            nodes = listOf(
                GuiNode(
                    id = 1,
                    text = "",
                    contentDesc = "账号邮箱",
                    resourceId = "com.example.mail:id/email_input",
                    className = "android.widget.EditText",
                    packageName = "com.example.mail",
                    clickable = true,
                    scrollable = false,
                    editable = true,
                    bounds = Rect(108, 480, 972, 600),
                ),
                GuiNode(
                    id = 2,
                    text = "实名证件 11010519491231002X 确认登录",
                    contentDesc = "",
                    resourceId = "com.example.mail:id/btn_submit",
                    className = "android.widget.Button",
                    packageName = "com.example.mail",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(216, 720, 864, 840),
                ),
            ),
        )

        val formatted = AccessibilityNodeTreeReader.formatIndexedForPhoneAgent(
            observation = observation,
            displayWidth = 1080,
            displayHeight = 2400,
            maxNodes = 20,
        )

        assertTrue(formatted.contains("当前应用：com.example.mail（.LoginActivity）"))
        assertTrue(formatted.contains("[#1] desc=\"账号邮箱\" id=email_input editable @[500,225]"))
        assertTrue(formatted.contains("[#2]"))
        assertTrue(formatted.contains("id=btn_submit clickable @[500,325]"))
        assertFalse(formatted.contains("11010519491231002X"))
        assertTrue(formatted.contains("«身份证 ****002X»"))
    }

    @Test
    fun `secret vault safety gate allows password field while blocking own app`() {
        val gate = GuiSafetyGate(ownPackageName = "top.wkbin.taixu")
        gate.recordObservation(
            ScreenObservation(
                packageName = "com.example.mail",
                activityName = ".LoginActivity",
                nodes = listOf(
                    GuiNode(
                        id = 1,
                        text = "",
                        contentDesc = "密码",
                        resourceId = "com.example.mail:id/password",
                        className = "android.widget.EditText",
                        packageName = "com.example.mail",
                        clickable = true,
                        scrollable = false,
                        editable = true,
                        bounds = Rect(100, 500, 980, 620),
                    ),
                ),
            ),
        )
        // Plain PasteText is blocked on password fields by default, whereas vault secret injection is allowed.
        assertEquals(GuiSafetyVerdictKind.BLOCK_SECRET_FIELD, gate.evaluateAction(GuiPrimitive.PasteText("123456")).kind)
        assertEquals(GuiSafetyVerdictKind.ALLOW, gate.evaluateSecretVaultInjection().kind)

        gate.recordObservation(
            ScreenObservation(
                packageName = "top.wkbin.taixu",
                activityName = ".MainActivity",
                nodes = emptyList(),
            ),
        )
        assertEquals(GuiSafetyVerdictKind.BLOCK_OWN_APP, gate.evaluateSecretVaultInjection().kind)
    }
}
