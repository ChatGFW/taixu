package top.wkbin.taixu.harness.gemini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import top.wkbin.taixu.harness.ApiMessage
import top.wkbin.taixu.harness.ContextWindowPolicy
import top.wkbin.taixu.harness.ModelConfig
import top.wkbin.taixu.harness.ProviderClient
import top.wkbin.taixu.harness.ReasoningAdapter
import top.wkbin.taixu.harness.ReasoningEffort
import top.wkbin.taixu.harness.ReasoningMode
import top.wkbin.taixu.harness.diagnostics.PromptCacheBoundary
import top.wkbin.taixu.harness.toJsonRequestBody

internal object GeminiRequestBuilder {
    private val DATA_URL_REGEX = Regex("^data:([^;,]+);base64,(.+)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun buildRequest(
        model: ModelConfig,
        messages: List<ApiMessage>,
        stream: Boolean,
        json: Json,
    ): Request {
        val systemPrompt = StringBuilder()
        val callIdToName = mutableMapOf<String, String>()
        val contents = mutableListOf<JsonObject>()

        var idx = 0
        while (idx < messages.size) {
            val msg = messages[idx]
            when (msg.role) {
                "system" -> {
                    if (!msg.content.isNullOrBlank()) {
                        if (systemPrompt.isNotEmpty()) systemPrompt.append("\n\n")
                        systemPrompt.append(msg.content)
                    }
                    idx++
                }
                "user" -> {
                    val parts = buildUserParts(msg)
                    appendContent(contents, "user", parts)
                    idx++
                }
                "assistant" -> {
                    val parts = buildAssistantParts(msg, callIdToName, json)
                    if (parts.isNotEmpty()) {
                        appendContent(contents, "model", parts)
                    }
                    idx++
                }
                "tool" -> {
                    val toolParts = mutableListOf<JsonObject>()
                    while (idx < messages.size && messages[idx].role == "tool") {
                        val toolMsg = messages[idx]
                        val fnName = callIdToName[toolMsg.tool_call_id.orEmpty()].orEmpty().ifBlank { "tool_result" }
                        toolParts += buildJsonObject {
                            put(
                                "functionResponse",
                                buildJsonObject {
                                    put("name", fnName)
                                    put("response", buildJsonObject { put("output", toolMsg.content.orEmpty()) })
                                },
                            )
                        }
                        idx++
                    }
                    appendContent(contents, "user", JsonArray(toolParts))
                }
                else -> idx++
            }
        }

        val dynamicTools = if (model.pureChatMode) emptyList() else ProviderClient.buildDynamicTools(model)
        if (model.capabilities.textTools && dynamicTools.isNotEmpty()) {
            systemPrompt.append("\n\n## 可用工具 JSON 定义（必须严格按此 name 与参数输出）\n")
                .append(ProviderClient.buildToolsTextDescription(dynamicTools))
        }
        val toolSchemaTokens =
            if (model.capabilities.nativeTools) ContextWindowPolicy.estimateToolDefinitionTokens(dynamicTools) else 0

        val maxOutput = ContextWindowPolicy.outputBudget(
            configured = model.maxTokens,
            providerDefault = 8_192,
            messages = messages,
            contextTokens = model.contextTokens,
            modelId = model.model,
            providerId = model.provider,
            toolSchemaTokens = toolSchemaTokens,
        )

        val requestJson = buildJsonObject {
            val cleanSystem = PromptCacheBoundary.stripMarker(systemPrompt.toString())
            if (cleanSystem.isNotBlank()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", cleanSystem) }) })
                    },
                )
            }
            put("contents", JsonArray(contents))
            put(
                "generationConfig",
                buildJsonObject {
                    model.temperature?.let { put("temperature", it) }
                    model.topP?.let { put("topP", it) }
                    put("maxOutputTokens", maxOutput)
                    buildThinkingConfig(model)?.let { put("thinkingConfig", it) }
                },
            )
            if (model.capabilities.nativeTools && dynamicTools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put(
                                    "functionDeclarations",
                                    buildJsonArray {
                                        dynamicTools.forEach { def ->
                                            add(
                                                buildJsonObject {
                                                    put("name", def.function.name)
                                                    put("description", def.function.description)
                                                    put("parameters", GeminiToolSchemaProjector.project(def.function.parameters))
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    },
                )
            }
        }

        val normalizedModel = normalizeModelId(model.model)
        val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
        val url = "${model.baseUrl.trimEnd('/')}/models/$normalizedModel:$action"
        return Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .apply {
                model.apiKey?.takeIf { it.isNotBlank() }?.let { header("x-goog-api-key", it) }
                ProviderClient.parseCustomHeaders(model.customHeaders).forEach { (k, v) -> header(k, v) }
            }
            .post(requestJson.toJsonRequestBody(ProviderClient.JSON_MEDIA_TYPE))
            .build()
    }

    internal fun normalizeModelId(raw: String): String =
        raw.trim().removePrefix("publishers/google/models/").removePrefix("models/")

    internal fun buildThinkingConfig(model: ModelConfig): JsonObject? {
        if (model.reasoningMode == ReasoningMode.AUTO) return null
        val lower = normalizeModelId(model.model).lowercase()
        val isLegacyNonThinking = lower.contains("gemini-1.") ||
            (lower.contains("gemini-2.0") && !lower.contains("thinking"))
        if (isLegacyNonThinking) return null
        val usesThinkingLevel = lower.contains("gemini-3") || lower.contains("gemini-4") || lower.contains("gemma-4")
        return if (usesThinkingLevel) {
            val level = when (model.reasoningMode) {
                ReasoningMode.DISABLED -> if (lower.contains("flash")) "MINIMAL" else "LOW"
                ReasoningMode.ENABLED -> when (model.reasoningEffort) {
                    ReasoningEffort.LOW -> "LOW"
                    ReasoningEffort.MEDIUM -> "MEDIUM"
                    ReasoningEffort.HIGH, ReasoningEffort.MAX -> "HIGH"
                    null -> "MEDIUM"
                }
                ReasoningMode.AUTO -> return null
            }
            buildJsonObject {
                put("thinkingLevel", level)
                put("includeThoughts", model.reasoningMode != ReasoningMode.DISABLED)
            }
        } else {
            val rawBudget = ReasoningAdapter.geminiBudget(model)
            val effectiveBudget = if ((lower.contains("2.5-pro") || lower.contains("2.5_pro")) &&
                model.reasoningMode == ReasoningMode.DISABLED
            ) {
                maxOf(rawBudget, 128)
            } else {
                rawBudget
            }
            buildJsonObject {
                put("thinkingBudget", effectiveBudget)
                put("includeThoughts", model.reasoningMode != ReasoningMode.DISABLED)
            }
        }
    }

    private fun appendContent(contents: MutableList<JsonObject>, role: String, parts: JsonArray) {
        if (parts.isEmpty()) return
        val prev = contents.lastOrNull()
        val prevRole = (prev?.get("role") as? JsonPrimitive)?.contentOrNull
        if (prev != null && prevRole == role) {
            val merged = buildJsonArray {
                (prev["parts"] as? JsonArray)?.forEach { add(it) }
                parts.forEach { add(it) }
            }
            contents[contents.lastIndex] = buildJsonObject {
                put("role", role)
                put("parts", merged)
            }
        } else {
            contents += buildJsonObject {
                put("role", role)
                put("parts", parts)
            }
        }
    }

    private fun buildUserParts(msg: ApiMessage): JsonArray = buildJsonArray {
        if (!msg.content.isNullOrBlank()) {
            add(buildJsonObject { put("text", msg.content) })
        }
        msg.imageUrls.forEach { imageUrl ->
            val dataMatch = DATA_URL_REGEX.find(imageUrl.trim())
            if (dataMatch != null) {
                add(
                    buildJsonObject {
                        put(
                            "inlineData",
                            buildJsonObject {
                                put("mimeType", dataMatch.groupValues[1])
                                put("data", dataMatch.groupValues[2].replace("\n", "").replace("\r", ""))
                            },
                        )
                    },
                )
            } else if (imageUrl.isNotBlank()) {
                add(
                    buildJsonObject {
                        put(
                            "fileData",
                            buildJsonObject {
                                put("fileUri", imageUrl)
                            },
                        )
                    },
                )
            }
        }
        if (msg.content.isNullOrBlank() && msg.imageUrls.isEmpty()) {
            add(buildJsonObject { put("text", "") })
        }
    }

    private fun buildAssistantParts(
        msg: ApiMessage,
        callIdToName: MutableMap<String, String>,
        json: Json,
    ): JsonArray = buildJsonArray {
        if (!msg.content.isNullOrBlank()) {
            add(buildJsonObject { put("text", msg.content) })
        }
        msg.tool_calls.orEmpty().forEach { call ->
            val name = call.function.name.ifBlank { "unknown" }
            callIdToName[call.id] = name
            val argsObj = runCatching {
                json.parseToJsonElement(call.function.arguments.ifBlank { "{}" }) as? JsonObject
            }.getOrNull() ?: JsonObject(emptyMap())
            add(
                buildJsonObject {
                    put(
                        "functionCall",
                        buildJsonObject {
                            put("name", name)
                            put("args", argsObj)
                        },
                    )
                    call.extra_content?.google?.thought_signature
                        ?.takeIf { it.isNotBlank() && isValidGeminiThoughtSignature(it) }
                        ?.let { sig -> put("thoughtSignature", sig) }
                },
            )
        }
    }

    private fun isValidGeminiThoughtSignature(signature: String): Boolean {
        val trimmed = signature.trim()
        return !trimmed.startsWith("rs_") && !trimmed.startsWith("enc_") && !trimmed.startsWith("gAAAA")
    }
}
