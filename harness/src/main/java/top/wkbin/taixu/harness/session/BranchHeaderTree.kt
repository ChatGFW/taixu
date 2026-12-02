package top.wkbin.taixu.harness.session

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import top.wkbin.taixu.core.database.HarnessEntryEntity
import top.wkbin.taixu.core.database.HarnessEntryHeader
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.subagent.SUBAGENT_TASK_MARKER
import top.wkbin.taixu.harness.subagent.subagentTaskStartIndex

/**
 * 基于轻量 [HarnessEntryHeader]（不含 payloadJson）的会话树回溯与按需解码工具：
 * 仅对子任务锚点候选（user）与分支末尾预览候选（assistant/user）单条读取解码，
 * 避免全表拉取长会话历史与还原外置大文件导致的 Java 堆 OOM。
 */
internal object BranchHeaderTree {
    private const val MAX_CACHED_MESSAGES = 64
    private const val MAX_CACHEABLE_TEXT_CHARS = 16_384

    fun buildPath(leafId: String, headerMap: Map<String, HarnessEntryHeader>): List<HarnessEntryHeader> =
        buildList {
            var current = headerMap[leafId]
            val visited = HashSet<String>()
            while (current != null && visited.add(current.id)) {
                add(current)
                current = current.parentId?.let(headerMap::get)
            }
        }.asReversed()

    suspend fun findTaskAnchor(
        path: List<HarnessEntryHeader>,
        decodeById: suspend (String) -> HarnessMessage?,
    ): Pair<HarnessEntryHeader, UserMessage>? {
        var fallback: Pair<HarnessEntryHeader, UserMessage>? = null
        for (header in path) {
            currentCoroutineContext().ensureActive()
            if (header.entryType != "message" || (header.customType != null && header.customType != "user")) continue
            val user = decodeById(header.id) as? UserMessage ?: continue
            if (user.text.trimStart().startsWith(SUBAGENT_TASK_MARKER)) return header to user
            fallback = header to user
        }
        return fallback
    }

    suspend fun findPreview(
        scopedPath: List<HarnessEntryHeader>,
        kind: ConversationBranchKind,
        decodeById: suspend (String) -> HarnessMessage?,
    ): String {
        for (header in scopedPath.asReversed()) {
            currentCoroutineContext().ensureActive()
            if (header.entryType != "message") continue
            if (header.customType != null && header.customType != "assistant" && header.customType != "user") continue
            val message = decodeById(header.id) ?: continue
            val candidate = when (message) {
                is AssistantText -> message.text.takeIf { it.isNotBlank() }?.let(::branchPreviewText)
                is UserMessage -> if (kind == ConversationBranchKind.SUBAGENT) {
                    subagentTaskTitle(message.text)
                } else {
                    message.text.takeIf { it.isNotBlank() }?.let(::branchPreviewText)
                }
                else -> null
            }
            if (candidate != null) return candidate
        }
        return ""
    }

    fun newBoundedMessageCache(): MutableMap<String, HarnessMessage?> =
        object : LinkedHashMap<String, HarnessMessage?>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HarnessMessage?>?): Boolean =
                size > MAX_CACHED_MESSAGES
        }

    fun isCacheable(message: HarnessMessage?): Boolean = when (message) {
        null -> true
        is UserMessage -> message.text.length <= MAX_CACHEABLE_TEXT_CHARS
        is AssistantText -> message.textContent.length <= MAX_CACHEABLE_TEXT_CHARS
        else -> false
    }

    suspend fun loadTaskBranch(
        repository: HarnessRuntimeRepository,
        sessionId: String,
        laneName: String,
        maxEntries: Int,
        decode: (HarnessEntryEntity) -> HarnessMessage?,
    ): List<HarnessMessage> {
        val lane = repository.ensureLane(sessionId, laneName)
        val leafId = lane.leafId ?: return emptyList()
        val headerMap = repository.listEntryHeaders(sessionId).associateBy { it.id }
        val path = buildPath(leafId, headerMap)
        val anchor = findTaskAnchor(path) { id -> repository.findEntry(sessionId, id)?.let(decode) }
        return when {
            anchor == null -> repository.branchTail(sessionId, leafId, maxEntries).mapNotNull(decode)
            anchor.first.sequence > 0L -> {
                val tail = repository.branchMessagesFrom(sessionId, leafId, anchor.first.sequence, maxEntries)
                    .mapNotNull { currentCoroutineContext().ensureActive(); decode(it) }
                if (tail.firstOrNull()?.id == anchor.second.id) tail else listOf(anchor.second) + tail
            }
            else -> {
                val full = repository.branchTail(sessionId, leafId, maxEntries).mapNotNull(decode)
                full.drop(subagentTaskStartIndex(full) ?: 0)
            }
        }
    }
}
