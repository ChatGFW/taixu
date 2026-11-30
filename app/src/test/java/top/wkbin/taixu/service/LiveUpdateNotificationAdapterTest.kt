package top.wkbin.taixu.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdateNotificationAdapterTest {

    @Test
    fun detectsXiaomiSubBrands() {
        assertTrue(LiveUpdateNotificationAdapter.isXiaomiBrand("Xiaomi", "Redmi"))
        assertTrue(LiveUpdateNotificationAdapter.isXiaomiBrand("POCO", "POCO"))
        assertFalse(LiveUpdateNotificationAdapter.isXiaomiBrand("vivo", "iQOO"))
    }

    @Test
    fun buildsHyperOsFocusParamWithinByteBudget() {
        val longTitle = "超长任务标题".repeat(80)
        val longBody = "工具步骤正在执行大量文件分析与构建操作".repeat(120)
        val jsonText = LiveUpdateNotificationAdapter.buildHyperOsFocusParam(
            business = "taixu_agent_session",
            chipWord = "执行中超长截断测试",
            title = longTitle,
            content = longBody,
        )
        val bytes = jsonText.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected <= 3072 bytes but got $bytes", bytes <= LiveUpdateNotificationAdapter.PARAM_MAX_BYTES)

        val root = Json.parseToJsonElement(jsonText).jsonObject
        val paramV2 = root.getValue("param_v2").jsonObject
        assertEqualsString("taixu_agent_session", paramV2.getValue("business").jsonPrimitive.content)
        val islandTitle = paramV2.getValue("param_island").jsonObject
            .getValue("bigIslandArea").jsonObject
            .getValue("imageTextInfoLeft").jsonObject
            .getValue("textInfo").jsonObject
            .getValue("title").jsonPrimitive.content
        assertTrue(islandTitle.length <= 6)
    }

    private fun assertEqualsString(expected: String, actual: String) {
        if (expected != actual) throw AssertionError("Expected <$expected> but was <$actual>")
    }
}
