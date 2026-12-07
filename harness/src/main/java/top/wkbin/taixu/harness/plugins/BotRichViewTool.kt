package top.wkbin.taixu.harness.plugins

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val TAIXU_VIEW_FENCE_OPEN = "```taixu-view"
private val TAIXU_VIEW_FENCE_REGEX = Regex("""```taixu-view\s*\n?([\s\S]*?)```""")

internal fun extractTaixuViewFence(text: String?): String? {
    if (text.isNullOrBlank() || !text.contains(TAIXU_VIEW_FENCE_OPEN)) return null
    val matches = TAIXU_VIEW_FENCE_REGEX.findAll(text).map { it.value.trim() }.toList()
    if (matches.isEmpty()) return null
    return matches.joinToString("\n").take(4_500)
}

/**
 * 富视图内联卡片工具（`show-view`）：
 * 允许 Bot 在群聊与私聊中直接输出结构化指标看板（metrics）、对比表格（table）、键值清单（kv）及可点击的快捷回复选项（actions），
 * 由客户端 Compose 原生渲染为交互卡片，避免纯文本大段刷屏。
 */
internal fun botRichViewTools(): List<PluginTool> {
    val metricItemSchema = buildJsonObject {
        put("type", "object")
        put("required", buildJsonArray { add(JsonPrimitive("label")); add(JsonPrimitive("value")) })
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                put("label", pluginStringProperty("指标名称，如「测试通过率」"))
                put("value", pluginStringProperty("指标数值，如「99.6%」或「142 ms」"))
                put("trend", pluginStringProperty("可选趋势或状态标记，如「+4.2%」「正常」「告警」"))
            },
        )
    }
    val kvItemSchema = buildJsonObject {
        put("type", "object")
        put("required", buildJsonArray { add(JsonPrimitive("key")); add(JsonPrimitive("value")) })
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                put("key", pluginStringProperty("字段名称"))
                put("value", pluginStringProperty("字段内容"))
            },
        )
    }
    val schema = buildJsonObject {
        put("type", "object")
        put("required", buildJsonArray { add(JsonPrimitive("title")); add(JsonPrimitive("kind")) })
        put("additionalProperties", false)
        put(
            "properties",
            buildJsonObject {
                put(
                    "title",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "卡片主标题")
                        put("minLength", 1)
                        put("maxLength", 120)
                    },
                )
                put(
                    "subtitle",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "可选副标题或口径说明")
                        put("maxLength", 240)
                    },
                )
                put(
                    "kind",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "卡片类型：metrics（指标看板）、table（对比表格）、kv（键值规格卡）、actions（快捷决策卡）")
                        put(
                            "enum",
                            buildJsonArray {
                                listOf("metrics", "table", "kv", "actions").forEach { add(JsonPrimitive(it)) }
                            },
                        )
                    },
                )
                put(
                    "metrics",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "kind=metrics 时的指标项列表（最多 8 项）")
                        put("maxItems", 8)
                        put("items", metricItemSchema)
                    },
                )
                put(
                    "columns",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "kind=table 时的表头列名列表（最多 6 列）")
                        put("maxItems", 6)
                        put("items", pluginStringProperty("列名"))
                    },
                )
                put(
                    "rows",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "kind=table 时的二维行数据（最多 20 行）")
                        put("maxItems", 20)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "array")
                                put("description", "单行单元格文本数组")
                                put("maxItems", 6)
                                put("items", pluginStringProperty("单元格文本"))
                            },
                        )
                    },
                )
                put(
                    "items",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "kind=kv 时的键值对列表（最多 16 项）")
                        put("maxItems", 16)
                        put("items", kvItemSchema)
                    },
                )
                put(
                    "actions",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "可选快捷交互回复按钮文案列表（点击后直接作为用户消息发出，最多 6 个）")
                        put("maxItems", 6)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "string")
                                put("description", "按钮文案，不超过 40 字")
                                put("maxLength", 40)
                            },
                        )
                    },
                )
            },
        )
    }

    return listOf(
        PluginTool(
            id = "show-view",
            description = "在当前私聊或群聊气泡中内联渲染富视图交互卡片（支持 metrics 指标看板、table 方案对比表、kv 键值规格卡、actions 快捷点选按钮）。调用后界面自动展示卡片，正文中无需重复粘贴 JSON。",
            schema = schema,
        ) { request ->
            val args = request.arguments
            val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val kind = args["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (title.isEmpty()) return@PluginTool PluginToolOutput(false, "title 不能为空")
            if (kind !in setOf("metrics", "table", "kv", "actions")) {
                return@PluginTool PluginToolOutput(false, "kind 必须是 metrics / table / kv / actions 之一")
            }
            val subtitle = args["subtitle"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val metrics = (args["metrics"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val value = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (label.isEmpty() || value.isEmpty()) return@mapNotNull null
                val trend = obj["trend"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                buildJsonObject {
                    put("label", label.take(48))
                    put("value", value.take(64))
                    trend?.let { put("trend", it.take(32)) }
                }
            }.take(8)
            val columns = (args["columns"] as? JsonArray).orEmpty()
                .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty)?.take(48) }
                .take(6)
            val rows = (args["rows"] as? JsonArray).orEmpty().mapNotNull { rowEl ->
                val arr = rowEl as? JsonArray ?: return@mapNotNull null
                buildJsonArray {
                    arr.take(6).forEach { cell ->
                        add(JsonPrimitive(cell.jsonPrimitive.contentOrNull?.trim().orEmpty().take(120)))
                    }
                }
            }.take(20)
            val kvItems = (args["items"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val k = obj["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val v = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (k.isEmpty() || v.isEmpty()) return@mapNotNull null
                buildJsonObject {
                    put("key", k.take(48))
                    put("value", v.take(160))
                }
            }.take(16)
            val actions = (args["actions"] as? JsonArray).orEmpty()
                .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty)?.take(40) }
                .distinct()
                .take(6)

            val hasPrimaryBody = when (kind) {
                "metrics" -> metrics.isNotEmpty()
                "table" -> columns.isNotEmpty() || rows.isNotEmpty()
                "kv" -> kvItems.isNotEmpty()
                "actions" -> actions.isNotEmpty()
                else -> false
            }
            if (!hasPrimaryBody && actions.isEmpty()) {
                return@PluginTool PluginToolOutput(false, "show-view($kind) 缺少对应的数据项或快捷操作列表")
            }

            val normalized = buildJsonObject {
                put("title", title.take(120))
                subtitle?.let { put("subtitle", it.take(240)) }
                put("kind", kind)
                if (metrics.isNotEmpty()) put("metrics", JsonArray(metrics))
                if (columns.isNotEmpty()) {
                    put("columns", buildJsonArray { columns.forEach { add(JsonPrimitive(it)) } })
                }
                if (rows.isNotEmpty()) put("rows", JsonArray(rows))
                if (kvItems.isNotEmpty()) put("items", JsonArray(kvItems))
                if (actions.isNotEmpty()) {
                    put("actions", buildJsonArray { actions.forEach { add(JsonPrimitive(it)) } })
                }
            }
            val block = "$TAIXU_VIEW_FENCE_OPEN\n$normalized\n```"
            PluginToolOutput(
                true,
                "✅ 已在当前消息中挂载富视图卡片「$title」（界面会自动渲染，正文中请直接给出简明结论，无需重复粘贴 JSON）：\n$block",
            )
        },
    )
}
