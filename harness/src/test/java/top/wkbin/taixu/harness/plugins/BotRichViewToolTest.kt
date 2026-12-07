package top.wkbin.taixu.harness.plugins

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.plugin.packages.PackageSchemas

class BotRichViewToolTest {
    @Test
    fun `show-view schema conforms to strict PackageSchemas and emits canonical fence`() = runBlocking {
        val tool = botRichViewTools().single()
        PackageSchemas.requireSupported(tool.schema)

        val args = buildJsonObject {
            put("title", "构建健康看板")
            put("subtitle", "Debug 单元回归")
            put("kind", "metrics")
            put(
                "metrics",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("label", "单测通过率")
                            put("value", "100%")
                            put("trend", "+1.2%")
                        },
                    )
                },
            )
            put(
                "actions",
                buildJsonArray {
                    add(JsonPrimitive("立即推送"))
                    add(JsonPrimitive("查看详情"))
                },
            )
        }
        assertTrue(PackageSchemas.valid(tool.schema, args))

        val output = tool.execute(PluginToolRequest(arguments = args, sessionId = "s1", workspace = "", operationId = null))
        assertTrue(output.success)
        assertTrue(output.text.contains("```taixu-view"))
        assertTrue(output.text.contains("\"title\":\"构建健康看板\""))
        assertTrue(output.text.contains("\"立即推送\""))
    }

    @Test
    fun `show-view rejects empty payload`() = runBlocking {
        val tool = botRichViewTools().single()
        val invalid = buildJsonObject {
            put("title", "空卡片")
            put("kind", "metrics")
        }
        val output = tool.execute(PluginToolRequest(arguments = invalid, sessionId = "s1", workspace = "", operationId = null))
        assertFalse(output.success)
    }
}
