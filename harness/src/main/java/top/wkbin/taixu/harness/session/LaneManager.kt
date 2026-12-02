package top.wkbin.taixu.harness.session

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.core.database.HarnessRuntimeRepository
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.subagent.subagentTaskStartIndex
enum class ConversationBranchKind { MAIN, BRANCH, SUBAGENT, HISTORY }

data class ConversationBranch(
    val id: String,
    val name: String,
    /** Durable lane name used to load a read-only transcript. */
    val laneName: String? = null,
    val leafId: String?,
    val depth: Int,
    val preview: String,
    val updatedAt: Long,
    val kind: ConversationBranchKind,
    val isCurrent: Boolean,
    val isBusy: Boolean,
    val faulted: Boolean,
    val toolCallCount: Int,
)

/** Public lane surface: create, inspect, navigate, and project shared conversation branches. */
class LaneManager(
    private val repository: HarnessRuntimeRepository,
    private val treeStore: SessionTreeStore,
) {
    suspend fun create(sessionId: String, name: String, atEntryId: String? = null): HarnessLaneEntity {
        require(LANE_NAME.matches(name)) { "Invalid lane name: $name" }
        require(repository.findLane(sessionId, name) == null) { "Lane already exists: $name" }
        return repository.ensureLane(sessionId, name, atEntryId)
    }

    suspend fun get(sessionId: String, name: String): HarnessLaneEntity? = repository.findLane(sessionId, name)
    fun observe(sessionId: String): Flow<List<HarnessLaneEntity>> = repository.observeLanes(sessionId)
    suspend fun transcript(sessionId: String, name: String): List<HarnessMessage> = treeStore.load(sessionId, name)

    /** Loads only the isolated child task, excluding the parent conversation shared before the fork. */
    suspend fun subagentTranscript(sessionId: String, laneName: String): List<HarnessMessage> {
        require(laneName.startsWith(SUBAGENT_PREFIX)) { "Not a subagent lane: $laneName" }
        val loaded = treeStore.loadTaskBranch(sessionId, laneName)
        val taskStart = subagentTaskStartIndex(loaded) ?: 0
        return loaded.drop(taskStart)
    }

    /** Projects named lanes and otherwise-unreferenced tree leaves into a branch browser model. */
    suspend fun branches(sessionId: String): List<ConversationBranch> {
        val headers = repository.listEntryHeaders(sessionId)
        val lanes = repository.observeLanes(sessionId).first()
        currentCoroutineContext().ensureActive()
        val main = lanes.firstOrNull { it.name == SessionTreeStore.MAIN_LANE }
        val headerMap = headers.associateBy { it.id }
        val parentIds = headers.mapNotNullTo(mutableSetOf()) { it.parentId }
        val leafIds = headers.asSequence().map { it.id }.filter { it !in parentIds }.toList()
        val targets = (leafIds + lanes.mapNotNull { it.leafId } + listOfNotNull(main?.leafId)).distinct()
        val lanesByLeaf = lanes.filter { it.name != SessionTreeStore.MAIN_LANE }
            .groupBy { it.leafId }
        val decodedCache = BranchHeaderTree.newBoundedMessageCache()
        suspend fun decodeById(id: String): HarnessMessage? {
            if (decodedCache.containsKey(id)) return decodedCache[id]
            val decoded = repository.findEntry(sessionId, id)?.let(treeStore::decode)
            if (BranchHeaderTree.isCacheable(decoded)) decodedCache[id] = decoded
            return decoded
        }

        return targets.mapIndexed { index, leafId ->
            currentCoroutineContext().ensureActive()
            val pathHeaders = BranchHeaderTree.buildPath(leafId, headerMap)
            val namedLane = pathHeaders.asReversed().firstNotNullOfOrNull { entry ->
                lanesByLeaf[entry.id]?.firstOrNull()
            }
            val kind = when {
                namedLane?.name?.startsWith(SUBAGENT_PREFIX) == true -> ConversationBranchKind.SUBAGENT
                namedLane?.name?.startsWith(BRANCH_PREFIX) == true -> ConversationBranchKind.BRANCH
                leafId == main?.leafId -> ConversationBranchKind.MAIN
                else -> ConversationBranchKind.HISTORY
            }
            val anchor = if (kind == ConversationBranchKind.SUBAGENT) {
                BranchHeaderTree.findTaskAnchor(pathHeaders, ::decodeById)
            } else null
            val scopedPathHeaders = when {
                kind != ConversationBranchKind.SUBAGENT -> pathHeaders
                anchor != null -> pathHeaders.dropWhile { it.id != anchor.first.id }
                else -> pathHeaders.dropWhile { it.entryType != "message" }.ifEmpty { pathHeaders }
            }
            val roleName = namedLane?.name.orEmpty()
                .removePrefix(SUBAGENT_PREFIX)
                .substringBefore(':')
                .ifBlank { "子智能体" }
            val displayName = when (kind) {
                ConversationBranchKind.MAIN -> "主线"
                ConversationBranchKind.BRANCH -> namedLane?.name.orEmpty()
                    .removePrefix(BRANCH_PREFIX)
                    .substringAfter(':', "分支 ${index + 1}")
                    .replace('-', ' ')
                ConversationBranchKind.SUBAGENT -> {
                    val taskName = anchor?.second?.text?.let(::subagentTaskTitle)
                    if (taskName.isNullOrBlank()) roleName else "$taskName · $roleName"
                }
                ConversationBranchKind.HISTORY -> "历史分支 ${index + 1}"
            }
            val preview = BranchHeaderTree.findPreview(scopedPathHeaders, kind, ::decodeById)
            val toolCallCount = scopedPathHeaders.count { it.customType == "tool_call" }
            ConversationBranch(
                // Always key by leaf: one named lane can sit on many leaf paths (siblings/descendants).
                id = namedLane?.let { "${it.name}@$leafId" } ?: "leaf:$leafId",
                name = displayName,
                laneName = namedLane?.name,
                leafId = leafId,
                depth = scopedPathHeaders.size,
                preview = preview,
                updatedAt = pathHeaders.lastOrNull()?.createdAt ?: namedLane?.updatedAt ?: 0L,
                kind = kind,
                isCurrent = leafId == main?.leafId,
                isBusy = namedLane?.currentOperationId != null ||
                    (main != null && leafId == main.leafId && main.currentOperationId != null),
                faulted = namedLane?.faulted == true,
                toolCallCount = toolCallCount,
            )
        }.sortedWith(compareByDescending<ConversationBranch> { it.isCurrent }.thenByDescending { it.updatedAt })
    }

    suspend fun createConversationBranch(sessionId: String, displayName: String, atEntryId: String): HarnessLaneEntity {
        val slug = displayName.trim().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '_').take(48)
            .ifBlank { "branch" }
        val laneName = "$BRANCH_PREFIX${java.util.UUID.randomUUID().toString().take(8)}:$slug"
        return create(sessionId, laneName, atEntryId)
    }

    suspend fun navigate(sessionId: String, name: String, targetEntryId: String?) {
        val lane = repository.findLane(sessionId, name) ?: error("Unknown lane $name")
        check(lane.currentOperationId == null) { "Lane $name is busy" }
        repository.moveLane(sessionId, name, targetEntryId)
    }

    companion object {
        private const val BRANCH_PREFIX = "branch:"
        private const val SUBAGENT_PREFIX = "subagent:"
        private val LANE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }
}

/**
 * Branch cards must never receive an entire generated-image data URL. Besides being useless as a
 * summary, laying out a multi-megabyte Base64 string can exhaust Compose's paragraph limits and
 * crash as soon as the branch browser is opened.
 */
internal fun branchPreviewText(text: String, maxLength: Int = 240): String {
    val out = StringBuilder(maxLength.coerceAtLeast(0))
    var cursor = 0
    while (cursor < text.length && out.length < maxLength) {
        val dataStart = text.indexOf("data:image/", cursor, ignoreCase = true)
        if (dataStart < 0) {
            out.append(text, cursor, minOf(text.length, cursor + (maxLength - out.length)))
            break
        }

        // Preserve the human-readable prefix, but discard the data URL itself without copying it.
        val markdownStart = text.lastIndexOf("![", dataStart).takeIf { start ->
            start >= cursor && text.indexOf("](", start).let { it in start until dataStart }
        }
        val htmlStart = text.lastIndexOf("<img", dataStart, ignoreCase = true).takeIf { it >= cursor }
        val mediaStart = listOfNotNull(markdownStart, htmlStart).maxOrNull() ?: dataStart
        val prefixEnd = minOf(mediaStart, cursor + (maxLength - out.length))
        out.append(text, cursor, prefixEnd)
        if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
        out.append("[图片]")

        val markdownEnd = text.indexOf(')', dataStart).takeIf { it >= 0 }
        val htmlEnd = text.indexOfAny(charArrayOf('"', '\'', '>', ' ', '\n', '\r', '\t'), dataStart)
            .takeIf { it >= 0 }
        cursor = listOfNotNull(markdownEnd, htmlEnd).minOrNull()?.plus(1) ?: text.length
    }
    return out.toString()
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(maxLength)
        .ifBlank { "[图片]" }
}

internal fun subagentTaskTitle(prompt: String): String? = prompt.lineSequence()
    .firstOrNull { it.trimStart().startsWith("任务目标：") }
    ?.substringAfter("任务目标：")
    ?.trim()
    ?.takeIf { it.isNotBlank() }
