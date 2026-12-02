package top.wkbin.taixu.harness.core

data class SearchableCapabilityItem<T>(
    val serverId: String,
    val name: String,
    val description: String,
    val payload: T,
)

/**
 * Pure weighted tool/capability discovery ranker inspired by claw-code's `ToolSearch` (`search_tool_specs`):
 * - `select:name1,name2`: exact canonical selection (case/punctuation/tool-suffix insensitive)
 * - `+term`: mandatory required term filter
 * - Weighted multi-term scoring across canonical name, server ID, and description
 */
object CapabilitySearchRanker {

    const val DEFAULT_MAX_RESULTS = 12
    const val MAX_RESULTS_CAP = 50

    fun <T> search(
        query: String,
        items: List<SearchableCapabilityItem<T>>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<SearchableCapabilityItem<T>> {
        val cap = maxResults.coerceIn(1, MAX_RESULTS_CAP)
        val lowered = query.trim().lowercase()
        if (lowered.isEmpty() || items.isEmpty()) return items.take(cap)

        if (lowered.startsWith("select:")) {
            val wanted = lowered.removePrefix("select:")
                .split(',')
                .map { canonicalToken(it.trim()) }
                .filter { it.isNotEmpty() }
            if (wanted.isEmpty()) return emptyList()
            return wanted.mapNotNull { token ->
                items.firstOrNull {
                    canonicalToken(it.name) == token || canonicalToken("${it.serverId}.${it.name}") == token
                }
            }.distinctBy { "${it.serverId}:${it.name}" }.take(cap)
        }

        val required = ArrayList<String>()
        val optional = ArrayList<String>()
        for (rawTerm in lowered.split(Regex("""[\s,]+"""))) {
            if (rawTerm.isEmpty()) continue
            if (rawTerm.startsWith("+") && rawTerm.length > 1) {
                required += rawTerm.substring(1)
            } else {
                optional += rawTerm
            }
        }
        val allTerms = required + optional
        if (allTerms.isEmpty()) return items.take(cap)

        val scored = ArrayList<Pair<Int, SearchableCapabilityItem<T>>>()
        for (item in items) {
            val lowerServer = item.serverId.lowercase()
            val lowerName = item.name.lowercase()
            val lowerDesc = item.description.lowercase()
            val canonicalName = canonicalToken(item.name)
            val canonicalFull = canonicalToken("${item.serverId} ${item.name}")
            val haystack = "$lowerServer $lowerName $lowerDesc $canonicalFull"

            if (required.any { req -> req !in haystack && canonicalToken(req) !in haystack }) {
                continue
            }

            var score = 0
            for (term in allTerms) {
                val cTerm = canonicalToken(term)
                if (lowerName == term) score += 12
                if (cTerm.isNotEmpty() && canonicalName == cTerm) score += 10
                if (term in lowerName) score += 6
                if (term in lowerServer) score += 4
                if (term in lowerDesc) score += 2
                if (cTerm.isNotEmpty() && cTerm in canonicalFull) score += 3
            }
            if (score > 0) {
                scored += score to item
            }
        }

        return scored
            .sortedWith(
                compareByDescending<Pair<Int, SearchableCapabilityItem<T>>> { it.first }
                    .thenBy { it.second.serverId }
                    .thenBy { it.second.name },
            )
            .map { it.second }
            .take(cap)
    }

    fun canonicalToken(raw: String): String {
        val builder = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.isLetterOrDigit()) builder.append(ch.lowercaseChar())
        }
        val token = builder.toString()
        return if (token.length > 4 && token.endsWith("tool")) token.dropLast(4) else token
    }
}
