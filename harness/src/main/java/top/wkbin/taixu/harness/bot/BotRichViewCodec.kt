package top.wkbin.taixu.harness.bot

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.model.bot.GroupMessage

data class BotRichMetric(
    val label: String,
    val value: String,
    val trend: String? = null,
)

data class BotRichKvItem(
    val key: String,
    val value: String,
)

data class BotRichViewPayload(
    val title: String,
    val subtitle: String? = null,
    val kind: String,
    val metrics: List<BotRichMetric> = emptyList(),
    val columns: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val items: List<BotRichKvItem> = emptyList(),
    val actions: List<String> = emptyList(),
)

data class ExtractedBotRichViews(
    val cleanedText: String,
    val views: List<BotRichViewPayload>,
)

object BotRichViewCodec {
    private val FENCE_REGEX = Regex("""```taixu-view\s*\n?([\s\S]*?)```""")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun extract(message: GroupMessage): ExtractedBotRichViews {
        val rawContent = message.content
        val stepBlocks = message.steps
            .asSequence()
            .filter { it.success == true && it.detail?.contains("```taixu-view") == true }
            .flatMap { step -> FENCE_REGEX.findAll(step.detail.orEmpty()).map { it.groupValues[1] } }
            .toList()
        val textBlocks = if (rawContent.contains("```taixu-view")) {
            FENCE_REGEX.findAll(rawContent).map { it.groupValues[1] }.toList()
        } else {
            emptyList()
        }
        if (stepBlocks.isEmpty() && textBlocks.isEmpty()) {
            return ExtractedBotRichViews(rawContent, emptyList())
        }
        val parsed = (stepBlocks + textBlocks)
            .mapNotNull(::parseJson)
            .distinctBy { "${it.kind}:${it.title}" }
        val cleaned = if (textBlocks.isNotEmpty()) {
            rawContent.replace(FENCE_REGEX, "").trim()
        } else {
            rawContent
        }
        return ExtractedBotRichViews(cleaned, parsed)
    }

    fun parseJson(rawJson: String): BotRichViewPayload? = runCatching {
        val obj = json.parseToJsonElement(rawJson.trim()) as? JsonObject ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "kv"
        val subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val metrics = (obj["metrics"] as? JsonArray).orEmpty().mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val label = m["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val value = m["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (label.isEmpty() || value.isEmpty()) null
            else BotRichMetric(label, value, m["trend"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() })
        }
        val columns = (obj["columns"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        val rows = (obj["rows"] as? JsonArray).orEmpty().mapNotNull { rowEl ->
            val arr = rowEl as? JsonArray ?: return@mapNotNull null
            arr.map { cell -> cell.jsonPrimitive.contentOrNull?.trim().orEmpty() }
        }
        val items = (obj["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val kv = el as? JsonObject ?: return@mapNotNull null
            val k = kv["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val v = kv["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (k.isEmpty() || v.isEmpty()) null else BotRichKvItem(k, v)
        }
        val actions = (obj["actions"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
        BotRichViewPayload(
            title = title,
            subtitle = subtitle,
            kind = kind,
            metrics = metrics,
            columns = columns,
            rows = rows,
            items = items,
            actions = actions,
        )
    }.getOrNull()
}
