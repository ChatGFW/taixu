package top.wkbin.taixu.harness

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Signed provider data stays separate from truncated display reasoning. */
@Serializable
data class AnthropicThinking(
    val provider: String,
    val endpoint: String,
    val model: String,
    val credentialScope: String,
    val blocks: List<JsonObject>,
) {
    val payloadBytes: Int get() = blocks.toString().toByteArray(Charsets.UTF_8).size

    fun matches(config: ModelConfig): Boolean =
        config.reasoningMode != ReasoningMode.DISABLED &&
            provider == config.provider &&
            endpoint == config.baseUrl.trimEnd('/') &&
            model == config.model &&
            credentialScope == ResponsesTurn.credentialScope(config)

    companion object {
        const val MAX_PAYLOAD_BYTES = 256_000

        fun capture(config: ModelConfig, blocks: List<JsonObject>): AnthropicThinking? {
            if (blocks.isEmpty()) return null
            return AnthropicThinking(
                config.provider,
                config.baseUrl.trimEnd('/'),
                config.model,
                ResponsesTurn.credentialScope(config),
                blocks,
            ).takeIf { it.payloadBytes <= MAX_PAYLOAD_BYTES }
        }
    }
}

internal class AnthropicThinkingStream {
    private class Block(val original: JsonObject) {
        val thinking = StringBuilder(original["thinking"]?.jsonPrimitive?.content.orEmpty())
        val signature = StringBuilder(original["signature"]?.jsonPrimitive?.content.orEmpty())

        fun finish(): JsonObject = if (original["type"]?.jsonPrimitive?.content == "redacted_thinking") original
            else JsonObject(original + mapOf("thinking" to JsonPrimitive(thinking.toString()), "signature" to JsonPrimitive(signature.toString())))
    }

    private val blocks = sortedMapOf<Int, Block>()
    fun start(index: Int, block: JsonObject, budget: StreamBudget) {
        if (block["type"]?.jsonPrimitive?.content in setOf("thinking", "redacted_thinking")) {
            budget.add(block.toString())
            blocks[index] = Block(block)
        }
    }
    fun appendThinking(index: Int, chunk: String) { blocks[index]?.thinking?.append(chunk) }
    fun appendSignature(index: Int, chunk: String) { blocks[index]?.signature?.append(chunk) }
    fun finish(): List<JsonObject> = blocks.values.map { it.finish() }
}
