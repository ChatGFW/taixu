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
class ScreenPiiMaskerTest {
    @Test
    fun `masks checksum verified resident ids and preserves invalid ones`() {
        assertEquals(
            "收件人信息 «身份证 ****0010» 请核对",
            ScreenPiiMasker.mask("收件人信息 110105199001010010 请核对"),
        )
        assertEquals(
            "«身份证 ****031X»",
            ScreenPiiMasker.mask("11010519900101031x"),
        )
        val invalidId = "编号 110105199001010011 无校验通过"
        assertEquals(invalidId, ScreenPiiMasker.mask(invalidId))
    }

    @Test
    fun `masks luhn verified cards while exempting order numbers`() {
        assertEquals(
            "付款账户 «银行卡 ****1111»",
            ScreenPiiMasker.mask("付款账户 4111 1111 1111 1111"),
        )
        val invalidLuhn = "流水参考 4111 1111 1111 1112"
        assertEquals(invalidLuhn, ScreenPiiMasker.mask(invalidLuhn))

        val orderNumber = "订单号 4111111111111111"
        assertEquals(orderNumber, ScreenPiiMasker.mask(orderNumber))
    }

    @Test
    fun `compact gui node summary masks card and id numbers before leaving device`() {
        val node = GuiNode(
            id = 1,
            text = "卡号 4111-1111-1111-1111",
            contentDesc = "身份证 110105199001010010",
            resourceId = "com.example:id/card_text",
            className = "android.widget.TextView",
            packageName = "com.example",
            clickable = false,
            scrollable = false,
            editable = false,
            bounds = Rect(0, 0, 100, 50),
        )
        val summary = node.toCompactString()
        assertFalse(summary.contains("4111"))
        assertFalse(summary.contains("110105"))
        assertTrue(summary.contains("«银行卡 ****1111»"))
        assertTrue(summary.contains("«身份证 ****0010»"))
    }
}
