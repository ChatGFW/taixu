package top.wkbin.taixu.harness.diagnostics

import java.util.LinkedHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import top.wkbin.taixu.harness.ChatUsage

@Serializable
enum class PromptCacheBreakReason {
    MODEL_OR_PROTOCOL_CHANGED,
    CONTEXT_COMPACTED,
    SYSTEM_PROMPT_DRIFT,
    TOOLS_SCHEMA_DRIFT,
    HISTORY_PREFIX_MUTATED,
    UPSTREAM_EVICTION_OR_TTL,
}

@Serializable
data class PromptCacheBreakEvent(
    val unexpected: Boolean,
    val reason: PromptCacheBreakReason,
    val previousCacheReadTokens: Long,
    val currentCacheReadTokens: Long,
    val tokenDrop: Long,
    val round: Int,
    val attempt: Int,
)

@Serializable
data class PromptCacheSessionStats(
    val trackedRequests: Int = 0,
    val expectedInvalidations: Int = 0,
    val unexpectedCacheBreaks: Int = 0,
    val totalCacheReadTokens: Long = 0,
    val totalCacheWriteTokens: Long = 0,
    val lastCacheReadTokens: Long = 0,
    val lastCacheWriteTokens: Long = 0,
    val lastBreak: PromptCacheBreakEvent? = null,
    val lastFirstChangedBlock: String? = null,
)

/** Marker and Anthropic block helper separating static system rules from dynamic tail context. */
object PromptCacheBoundary {
    const val DYNAMIC_MARKER = "__SYSTEM_PROMPT_DYNAMIC_BOUNDARY__"

    fun split(prompt: String): Pair<String, String?> {
        val idx = prompt.indexOf(DYNAMIC_MARKER)
        if (idx < 0) return prompt to null
        val staticHead = prompt.substring(0, idx).trimEnd()
        val dynamicTail = prompt.substring(idx + DYNAMIC_MARKER.length).trimStart()
        return staticHead to dynamicTail.takeIf { it.isNotEmpty() }
    }

    fun stripMarker(prompt: String): String {
        if (!prompt.contains(DYNAMIC_MARKER)) return prompt
        val (head, tail) = split(prompt)
        return when {
            head.isEmpty() -> tail.orEmpty()
            tail == null -> head
            else -> "$head\n\n$tail"
        }
    }

    fun anthropicSystemElement(prompt: String, cachingEnabled: Boolean, cacheControl: JsonObject): JsonElement {
        val (staticHead, dynamicTail) = split(prompt)
        if (!cachingEnabled) return JsonPrimitive(stripMarker(prompt))
        return buildJsonArray {
            if (staticHead.isNotEmpty()) {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", staticHead)
                    put("cache_control", cacheControl)
                })
            }
            if (!dynamicTail.isNullOrEmpty()) {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", dynamicTail)
                    if (staticHead.isEmpty()) put("cache_control", cacheControl)
                })
            }
        }
    }
}

/**
 * Tracks per-session prompt prefix fingerprints and provider cache usage to detect
 * unexpected KV cache invalidations without storing raw prompt text or credentials.
 */
class PromptCacheMonitor(
    private val maxSessions: Int = RequestDiagnosticsStore.MAX_SESSIONS,
    private val minTokenDropForBreak: Long = DEFAULT_MIN_DROP_TOKENS,
) {
    private data class RequestFingerprint(
        val operationId: String,
        val round: Int,
        val attempt: Int,
        val protocol: String,
        val modelFingerprint: String?,
        val systemFingerprint: String?,
        val toolsFingerprint: String?,
        val messageFingerprints: List<String>,
        val compactedInTurn: Boolean,
    )

    private data class SessionEntry(
        var pendingRequest: RequestFingerprint? = null,
        var lastSettledRequest: RequestFingerprint? = null,
        var lastCacheReadTokens: Long = 0,
        var stats: PromptCacheSessionStats = PromptCacheSessionStats(),
    )

    private val lock = Any()
    private val sessions = object : LinkedHashMap<String, SessionEntry>(maxSessions, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionEntry>?): Boolean =
            size > maxSessions
    }
    private val mutableStats = MutableStateFlow<Map<String, PromptCacheSessionStats>>(emptyMap())
    val stats: StateFlow<Map<String, PromptCacheSessionStats>> = mutableStats.asStateFlow()

    fun onRequestRecorded(snapshot: RequestContextSnapshot, governance: ContextGovernanceReport?) {
        val sectionMap = snapshot.sections.associate { it.label to it.fingerprint }
        val systemFp = sectionMap["system"] ?: sectionMap["instructions"] ?: sectionMap["messages[1] system"]
        val messageFps = snapshot.sections
            .filter { (it.label.startsWith("messages[") || it.label.startsWith("input[")) && !it.label.endsWith(" system") }
            .mapNotNull { it.fingerprint }
        val compacted = governance?.stages?.any { it.stage == ContextStage.COMPACTION && it.changedMessages > 0 } == true
        val fp = RequestFingerprint(
            operationId = snapshot.operationId,
            round = snapshot.round,
            attempt = snapshot.attempt,
            protocol = snapshot.protocol,
            modelFingerprint = sectionMap["model"],
            systemFingerprint = systemFp,
            toolsFingerprint = sectionMap["tools"],
            messageFingerprints = messageFps,
            compactedInTurn = compacted,
        )
        synchronized(lock) {
            val entry = sessions.getOrPut(snapshot.sessionId) { SessionEntry() }
            entry.pendingRequest = fp
            snapshot.firstChangedBlock?.let { diff ->
                entry.stats = entry.stats.copy(lastFirstChangedBlock = diff)
                publishLocked()
            }
        }
    }

    fun onUsageSettled(
        sessionId: String,
        operationId: String,
        round: Int,
        attempt: Int,
        usage: ChatUsage,
        compactedOverride: Boolean = false,
    ): PromptCacheBreakEvent? = synchronized(lock) {
        val entry = sessions.getOrPut(sessionId) { SessionEntry() }
        val currentReq = entry.pendingRequest?.takeIf {
            it.operationId == operationId && it.round == round
        } ?: RequestFingerprint(operationId, round, attempt, "", null, null, null, emptyList(), compactedOverride)
        val effectiveReq = if (compactedOverride && !currentReq.compactedInTurn) {
            currentReq.copy(compactedInTurn = true)
        } else {
            currentReq
        }
        val breakEvent = detectBreak(entry.lastSettledRequest, entry.lastCacheReadTokens, effectiveReq, usage.cacheReadTokens)
        val updated = entry.stats.copy(
            trackedRequests = entry.stats.trackedRequests + 1,
            expectedInvalidations = entry.stats.expectedInvalidations + if (breakEvent?.unexpected == false) 1 else 0,
            unexpectedCacheBreaks = entry.stats.unexpectedCacheBreaks + if (breakEvent?.unexpected == true) 1 else 0,
            totalCacheReadTokens = entry.stats.totalCacheReadTokens + usage.cacheReadTokens.coerceAtLeast(0),
            totalCacheWriteTokens = entry.stats.totalCacheWriteTokens + usage.cacheWriteTokens.coerceAtLeast(0),
            lastCacheReadTokens = usage.cacheReadTokens.coerceAtLeast(0),
            lastCacheWriteTokens = usage.cacheWriteTokens.coerceAtLeast(0),
            lastBreak = breakEvent ?: entry.stats.lastBreak,
        )
        entry.stats = updated
        entry.lastSettledRequest = effectiveReq
        entry.lastCacheReadTokens = usage.cacheReadTokens.coerceAtLeast(0)
        publishLocked()
        breakEvent
    }

    fun removeSession(sessionId: String) = synchronized(lock) {
        if (sessions.remove(sessionId) != null) publishLocked()
    }

    private fun publishLocked() {
        mutableStats.value = sessions.mapValues { it.value.stats }
    }

    private fun detectBreak(
        previous: RequestFingerprint?,
        previousCacheRead: Long,
        current: RequestFingerprint,
        currentCacheRead: Long,
    ): PromptCacheBreakEvent? {
        if (previous == null) return null
        val drop = (previousCacheRead - currentCacheRead).coerceAtLeast(0)
        val structuralDrift = classifyStructuralDrift(previous, current)
        // Flag structural prefix drift immediately if we either saw a real token drop OR already had cache hits;
        // also flag unexpected structural drift on multi-round turns even when provider omits cache metrics.
        if (structuralDrift != null) {
            val unexpected = structuralDrift != PromptCacheBreakReason.MODEL_OR_PROTOCOL_CHANGED &&
                structuralDrift != PromptCacheBreakReason.CONTEXT_COMPACTED
            if (drop >= minTokenDropForBreak || unexpected) {
                return PromptCacheBreakEvent(
                    unexpected = unexpected,
                    reason = structuralDrift,
                    previousCacheReadTokens = previousCacheRead,
                    currentCacheReadTokens = currentCacheRead,
                    tokenDrop = drop,
                    round = current.round,
                    attempt = current.attempt,
                )
            }
        }
        if (drop >= minTokenDropForBreak) {
            return PromptCacheBreakEvent(
                unexpected = false,
                reason = PromptCacheBreakReason.UPSTREAM_EVICTION_OR_TTL,
                previousCacheReadTokens = previousCacheRead,
                currentCacheReadTokens = currentCacheRead,
                tokenDrop = drop,
                round = current.round,
                attempt = current.attempt,
            )
        }
        return null
    }

    private fun classifyStructuralDrift(previous: RequestFingerprint, current: RequestFingerprint): PromptCacheBreakReason? {
        if (previous.protocol.isNotEmpty() && current.protocol.isNotEmpty() && previous.protocol != current.protocol) {
            return PromptCacheBreakReason.MODEL_OR_PROTOCOL_CHANGED
        }
        if (previous.modelFingerprint != null && current.modelFingerprint != null && previous.modelFingerprint != current.modelFingerprint) {
            return PromptCacheBreakReason.MODEL_OR_PROTOCOL_CHANGED
        }
        if (current.compactedInTurn) {
            return PromptCacheBreakReason.CONTEXT_COMPACTED
        }
        if (previous.systemFingerprint != null && current.systemFingerprint != null && previous.systemFingerprint != current.systemFingerprint) {
            return PromptCacheBreakReason.SYSTEM_PROMPT_DRIFT
        }
        if (previous.toolsFingerprint != null && current.toolsFingerprint != null && previous.toolsFingerprint != current.toolsFingerprint) {
            return PromptCacheBreakReason.TOOLS_SCHEMA_DRIFT
        }
        // Prefix messages before the previous turn's final message should remain append-only unless compacted.
        val sharedPrefixCount = (previous.messageFingerprints.size - 1).coerceAtLeast(0)
        if (sharedPrefixCount > 0 && current.messageFingerprints.size >= sharedPrefixCount) {
            for (i in 0 until sharedPrefixCount) {
                if (previous.messageFingerprints[i] != current.messageFingerprints[i]) {
                    return PromptCacheBreakReason.HISTORY_PREFIX_MUTATED
                }
            }
        }
        return null
    }

    companion object {
        const val DEFAULT_MIN_DROP_TOKENS = 2_000L
    }
}
