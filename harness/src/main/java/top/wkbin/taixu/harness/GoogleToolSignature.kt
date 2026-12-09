package top.wkbin.taixu.harness

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

@Serializable
data class GoogleExtraContent(
    val thought_signature: String? = null,
)

@Serializable
data class ToolCallExtraContent(
    val google: GoogleExtraContent? = null,
)

internal fun extractGoogleThoughtSignature(callObj: JsonObject): String? {
    val extra = callObj["extra_content"] as? JsonObject ?: return null
    val google = extra["google"] as? JsonObject ?: return null
    return (google["thought_signature"] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.contentOrNull
        ?.takeIf { it.isNotEmpty() }
}

private fun isLegacyEncryptedReasoningDetail(signature: String): Boolean {
    if (!signature.startsWith("{")) return false
    return signature.contains("\"type\"") && signature.contains("reasoning.encrypted")
}

internal fun encodeApiToolCalls(calls: List<ApiToolCall>, googleToolSignatures: Boolean): JsonArray =
    buildJsonArray {
        calls.forEach { call ->
            val sig = call.googleThoughtSignature
            add(
                buildJsonObject {
                    put("id", call.id)
                    put("type", call.type)
                    if (googleToolSignatures && sig != null && !isLegacyEncryptedReasoningDetail(sig)) {
                        put(
                            "extra_content",
                            buildJsonObject {
                                put("google", buildJsonObject { put("thought_signature", sig) })
                            },
                        )
                    }
                    put(
                        "function",
                        buildJsonObject {
                            put("name", call.function.name)
                            put("arguments", call.function.arguments)
                        },
                    )
                },
            )
        }
    }
