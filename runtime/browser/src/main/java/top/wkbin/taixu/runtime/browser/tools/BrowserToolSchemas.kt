package top.wkbin.taixu.runtime.browser.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import top.wkbin.taixu.core.browser.BrowserHelpRequests
import top.wkbin.taixu.core.browser.BrowserHumanControl
import top.wkbin.taixu.runtime.browser.BrowserEngine

internal object BrowserToolSchemas {
    private val strT = buildJsonObject { put("type", JsonPrimitive("string")) }
    private val intT = buildJsonObject { put("type", JsonPrimitive("integer")) }
    private val boolT = buildJsonObject { put("type", JsonPrimitive("boolean")) }
    private val objT = buildJsonObject { put("type", JsonPrimitive("object")) }

    fun schemaEl(
        properties: Map<String, JsonElement> = emptyMap(),
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("properties", buildJsonObject {
            properties.forEach { (name, el) -> put(name, el) }
        })
        if (required.isNotEmpty()) {
            put("required", JsonArray(required.map(::JsonPrimitive)))
        }
        put("additionalProperties", JsonPrimitive(false))
    }

    fun schema(
        properties: Map<String, String> = emptyMap(),
        required: List<String> = emptyList(),
    ): JsonObject = schemaEl(
        properties.entries.associate { (name, type) ->
            name to buildJsonObject { put("type", JsonPrimitive(type)) }
        },
        required,
    )

    val ACTIONS_SCHEMA: JsonElement = buildJsonObject {
        put("type", JsonPrimitive("array"))
        put("items", buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", buildJsonObject {
                put("type", strT)
                put("captureBody", boolT)
                put("url", strT)
                put("status", intT)
                put("headers", objT)
                put("body", strT)
                put("request", objT)
                put("response", objT)
                put("code", strT)
                put("value", strT)
            })
            put("required", JsonArray(listOf(JsonPrimitive("type"))))
        })
    }

    val HOOK_CREATE_SCHEMA: JsonObject = schemaEl(
        mapOf(
            "type" to strT,
            "target" to strT,
            "name" to strT,
            "method" to strT,
            "tab" to strT,
            "actions" to ACTIONS_SCHEMA,
            "captureStack" to boolT,
            "captureBody" to boolT,
            "enabled" to boolT,
        ),
        listOf("type", "target"),
    )

    val INJECT_SCHEMA: JsonObject = schemaEl(
        mapOf("code" to strT, "tab" to strT, "persistent" to boolT, "name" to strT),
        listOf("code"),
    )

    val DEBUG_SET_BP_SCHEMA: JsonObject = schemaEl(
        mapOf("url" to strT, "line" to intT, "column" to intT, "condition" to strT, "tab" to strT),
        listOf("url", "line"),
    )

    val DEBUG_STEP_SCHEMA: JsonObject = schemaEl(mapOf("step" to strT, "tab" to strT), listOf("step"))

    val DEBUG_EVAL_SCHEMA: JsonObject = schemaEl(
        mapOf("expression" to strT, "frame" to intT, "tab" to strT),
        listOf("expression"),
    )

    val DEBUG_SCOPE_SCHEMA: JsonObject = schemaEl(mapOf("frame" to intT, "scope" to intT, "tab" to strT))

    val REQUEST_TAKEOVER_SCHEMA: JsonObject = schemaEl(
        mapOf("reason" to strT, "url" to strT, "tab" to strT),
        listOf("reason"),
    )
}

internal suspend fun handleBrowserRequestTakeover(
    engine: BrowserEngine,
    args: JsonObject,
): BrowserMcpTools.InvokeResult {
    val reason = args["reason"]?.asString()?.trim().orEmpty().ifBlank { "需要人工登录或确认页面操作" }
    val targetUrl = args["url"]?.asString()?.trim().orEmpty()
    if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
        runCatching {
            val active = engine.activeTab()
            if (active != null) engine.navigate(active, targetUrl) else engine.openTab(targetUrl)
        }
    }
    BrowserHumanControl.setCoBrowsingEnabled(false)
    BrowserHelpRequests.resetDebounceForTest()
    BrowserHelpRequests.notifyPageActionRefused("browser.request_takeover", reason)
    return BrowserMcpTools.InvokeResult.okMessage(
        "已切换为人工接管状态并在用户界面弹出接管提醒（原因：$reason）。请立即暂停后续网页点击操作，向用户说明需要协助完成的步骤，等待用户交还控制权后再继续。",
    )
}
