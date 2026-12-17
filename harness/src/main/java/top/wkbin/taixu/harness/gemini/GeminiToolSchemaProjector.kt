package top.wkbin.taixu.harness.gemini

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 将标准 JSON Schema 投影为 Google Gemini `functionDeclarations.parameters` 接受的受限 OpenAPI 子集：
 * - 采用白名单过滤（丢弃 `$schema`、`$ref`、`exclusiveMinimum`、`additionalProperties` 等不被支持字段，`const` 转为 `enum`）；
 * - 展平可空联合类型（`"type": ["string", "null"]` 或 `anyOf` / `oneOf` 含 `null`）为目标类型 + `nullable: true`；
 * - 合并 `allOf` 节点中的 `properties` 与 `required`，并限制最大递归深度防栈溢出；
 * - 不对无参 `object` 注入空的 `"properties": {}`。
 */
internal object GeminiToolSchemaProjector {
    private const val MAX_DEPTH = 16
    private val ALLOWED_KEYS = setOf(
        "type",
        "format",
        "description",
        "nullable",
        "enum",
        "items",
        "properties",
        "required",
        "minItems",
        "maxItems",
        "minimum",
        "maximum",
        "minLength",
        "maxLength",
        "pattern",
        "propertyOrdering",
        "example",
    )

    fun project(schema: JsonObject): JsonObject = projectObject(schema, depth = 0)

    private fun projectObject(obj: JsonObject, depth: Int): JsonObject {
        if (depth >= MAX_DEPTH) return buildJsonObject { put("type", "string") }
        val merged = linkedMapOf<String, JsonElement>()
        var nullable = (obj["nullable"] as? JsonPrimitive)?.contentOrNull == "true"

        // 1. 合并 allOf（常用于组合多个对象字段约束）
        val allOfProps = linkedMapOf<String, JsonElement>()
        val allOfRequired = linkedSetOf<String>()
        (obj["allOf"] as? JsonArray)?.forEach { item ->
            val sub = (item as? JsonObject)?.let { projectObject(it, depth + 1) } ?: return@forEach
            (sub["properties"] as? JsonObject)?.let { allOfProps.putAll(it) }
            (sub["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let { allOfRequired.addAll(it) }
        }

        // 2. 规约 anyOf / oneOf（提取首个非 null 变体，若含 null 标记 nullable=true）
        val union = (obj["anyOf"] as? JsonArray) ?: (obj["oneOf"] as? JsonArray)
        var unionChoice: JsonObject? = null
        if (union != null) {
            val nonNull = mutableListOf<JsonObject>()
            union.forEach { el ->
                val sub = el as? JsonObject ?: return@forEach
                val typeStr = (sub["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()
                if (typeStr == "null") {
                    nullable = true
                } else {
                    nonNull += sub
                }
            }
            if (nonNull.isNotEmpty()) {
                val chosen = projectObject(nonNull.first(), depth + 1)
                val mergedProps = linkedMapOf<String, JsonElement>()
                val mergedReq = linkedSetOf<String>()
                nonNull.forEach { variant ->
                    val proj = projectObject(variant, depth + 1)
                    (proj["properties"] as? JsonObject)?.let { mergedProps.putAll(it) }
                    (proj["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let { mergedReq.addAll(it) }
                }
                unionChoice = if (mergedProps.isNotEmpty() && (chosen["type"] as? JsonPrimitive)?.contentOrNull == "object") {
                    buildJsonObject {
                        chosen.forEach { (k, v) -> if (k != "properties" && k != "required") put(k, v) }
                        put("properties", JsonObject(mergedProps))
                        // 多分支属性并集不再强制要求仅属于单分支的 required，避免 400
                        if (nonNull.size == 1 && mergedReq.isNotEmpty()) {
                            put("required", JsonArray(mergedReq.map(::JsonPrimitive)))
                        }
                    }
                } else {
                    chosen
                }
            }
        }

        obj.forEach { (key, value) ->
            when {
                key == "const" && value is JsonPrimitive -> {
                    merged["enum"] = JsonArray(listOf(value))
                }
                key !in ALLOWED_KEYS -> return@forEach
                key == "type" -> {
                    when (value) {
                        is JsonArray -> {
                            val types = value.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                            if ("null" in types) nullable = true
                            val primary = types.firstOrNull { it != "null" } ?: "string"
                            merged["type"] = JsonPrimitive(primary)
                        }
                        else -> merged["type"] = value
                    }
                }
                key == "properties" -> {
                    val map = linkedMapOf<String, JsonElement>()
                    (value as? JsonObject)?.forEach { (propName, propVal) ->
                        map[propName] = (propVal as? JsonObject)?.let { projectObject(it, depth + 1) } ?: propVal
                    }
                    if (map.isNotEmpty()) merged["properties"] = JsonObject(map)
                }
                key == "items" -> {
                    merged["items"] = when (value) {
                        is JsonObject -> projectObject(value, depth + 1)
                        is JsonArray -> value.firstOrNull()?.let { first ->
                            (first as? JsonObject)?.let { projectObject(it, depth + 1) } ?: first
                        } ?: buildJsonObject { put("type", "string") }
                        else -> value
                    }
                }
                else -> merged[key] = value
            }
        }

        if (unionChoice != null) {
            unionChoice.forEach { (k, v) ->
                if (!merged.containsKey(k)) merged[k] = v
            }
        }
        if (allOfProps.isNotEmpty()) {
            val combined = linkedMapOf<String, JsonElement>()
            (merged["properties"] as? JsonObject)?.let { combined.putAll(it) }
            combined.putAll(allOfProps)
            merged["properties"] = JsonObject(combined)
            if (!merged.containsKey("type")) merged["type"] = JsonPrimitive("object")
        }
        if (allOfRequired.isNotEmpty()) {
            val combinedReq = linkedSetOf<String>()
            (merged["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let { combinedReq.addAll(it) }
            combinedReq.addAll(allOfRequired)
            merged["required"] = JsonArray(combinedReq.map(::JsonPrimitive))
        }
        if (nullable && merged.containsKey("type")) {
            merged["nullable"] = JsonPrimitive(true)
        }
        return JsonObject(merged)
    }
}
