package top.wkbin.taixu.runtime

import java.io.File
import java.nio.file.Files
import top.wkbin.taixu.core.database.WorkspaceEntity
import top.wkbin.taixu.core.database.WorkspaceRepository

internal const val WORKSPACE_UNLINKED_MARKER = ".taixu-unlinked-project"
internal const val WORKSPACE_METADATA_FILE = ".taixu-project.properties"
private const val DISCOVERY_MAX_DEPTH = 3

internal data class WorkspaceProjectMetadata(
    val type: ProjectType? = null,
    val name: String? = null,
)

internal fun writeWorkspaceProjectMetadata(
    directory: File,
    name: String,
    type: ProjectType,
    source: ProjectImportSource,
) {
    File(directory, WORKSPACE_METADATA_FILE).writeText(
        "name=$name\ntype=${type.name}\nsource=${source.name}\nimportedAt=${System.currentTimeMillis()}\n",
        Charsets.UTF_8,
    )
}

internal fun readWorkspaceProjectMetadata(directory: File): WorkspaceProjectMetadata = runCatching {
    val metadata = File(directory, WORKSPACE_METADATA_FILE)
    if (!metadata.isFile) return@runCatching WorkspaceProjectMetadata()
    var type: ProjectType? = null
    var name: String? = null
    metadata.useLines(Charsets.UTF_8) { lines ->
        lines.forEach { raw ->
            when {
                raw.startsWith("type=") -> {
                    val typeName = raw.substringAfter("type=").trim()
                    type = ProjectType.entries.firstOrNull { it.name == typeName }
                }
                raw.startsWith("name=") -> {
                    name = raw.substringAfter("name=").trim().takeIf { it.isNotEmpty() }
                }
            }
        }
    }
    WorkspaceProjectMetadata(type = type, name = name)
}.getOrDefault(WorkspaceProjectMetadata())

/**
 * Filters [entities] to live workspace directories and drops any entity that acts as a strict
 * parent directory of another live entity (so stale deleted records cannot shadow live projects).
 */
internal fun filterActiveWorkspaceEntities(entities: List<WorkspaceEntity>): List<WorkspaceEntity> {
    val liveEntities = entities.filter { File(it.path).isDirectory }
    val livePaths = liveEntities.mapNotNull { runCatching { File(it.path).canonicalPath }.getOrNull() }.toSet()
    return liveEntities.filter { entity ->
        val entityCanonical = runCatching { File(entity.path).canonicalPath }.getOrNull() ?: return@filter true
        livePaths.none { otherPath ->
            otherPath != entityCanonical && otherPath.startsWith(entityCanonical + File.separator)
        }
    }
}

internal suspend fun syncWorkspaceDirectories(
    workspaceDir: File,
    workspaceDao: WorkspaceRepository,
    isValidProjectName: (String) -> Boolean,
) {
    workspaceDir.mkdirs()
    val base = workspaceDir.canonicalFile
    val existingEntities = workspaceDao.listAll()
    existingEntities.forEach { entity ->
        val canonical = runCatching { File(entity.path).canonicalFile }.getOrNull() ?: return@forEach
        if (isInsideWorkspaceRoot(base, canonical) && !canonical.exists()) {
            workspaceDao.delete(entity.name)
        }
    }

    val remaining = workspaceDao.listAll()
    val liveNames = remaining.mapTo(mutableSetOf()) { it.name }
    val livePaths = remaining
        .filter { File(it.path).isDirectory }
        .mapNotNullTo(mutableSetOf()) { runCatching { File(it.path).canonicalPath }.getOrNull() }

    // Phase 1: discover explicit workshop metadata up to depth 3 (covers projects/<name>, repos/<name>, work/<name>, etc.)
    suspend fun scanMetadataDirectories(parent: File, depth: Int) {
        if (depth > DISCOVERY_MAX_DEPTH) return
        val children = parent.listFiles().orEmpty()
            .filter { dir ->
                dir.isDirectory &&
                    !isSymlinkSafe(dir) &&
                    !dir.name.startsWith(".") &&
                    !File(dir, WORKSPACE_UNLINKED_MARKER).exists()
            }
            .sortedBy { it.name.lowercase() }
        for (dir in children) {
            val canonical = runCatching { dir.canonicalFile }.getOrNull() ?: continue
            if (canonical.path in livePaths) continue
            if (File(canonical, WORKSPACE_METADATA_FILE).isFile) {
                val meta = readWorkspaceProjectMetadata(canonical)
                val assignedName = allocateUniqueProjectName(meta.name, dir.name, liveNames, isValidProjectName)
                val createdAt = canonical.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
                workspaceDao.upsert(WorkspaceEntity(assignedName, canonical.path, createdAt))
                liveNames += assignedName
                livePaths += canonical.path
            } else if (depth < DISCOVERY_MAX_DEPTH) {
                scanMetadataDirectories(canonical, depth + 1)
            }
        }
    }
    scanMetadataDirectories(base, 1)

    // Phase 2: fallback scan for top-level directories without metadata (skip parent containers of nested projects)
    val topDirectories = base.listFiles().orEmpty()
        .filter { dir ->
            dir.isDirectory &&
                !isSymlinkSafe(dir) &&
                !dir.name.startsWith(".") &&
                dir.name != "sdcard" &&
                !File(dir, WORKSPACE_UNLINKED_MARKER).exists()
        }
        .sortedBy { it.name.lowercase() }
    for (dir in topDirectories) {
        val canonical = runCatching { dir.canonicalFile }.getOrNull() ?: continue
        if (canonical.path in livePaths) continue
        if (livePaths.any { other -> other.startsWith(canonical.path + File.separator) }) continue
        val hasContent = canonical.listFiles().orEmpty().any { !it.name.startsWith(".") }
        if (!isValidProjectName(dir.name) && !hasContent) continue
        val assignedName = allocateUniqueProjectName(
            preferred = dir.name.takeIf(isValidProjectName),
            dirName = dir.name,
            usedNames = liveNames,
            isValidProjectName = isValidProjectName,
        )
        val createdAt = canonical.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
        workspaceDao.upsert(WorkspaceEntity(assignedName, canonical.path, createdAt))
        liveNames += assignedName
        livePaths += canonical.path
    }
}

internal fun safeDirectorySize(file: File): Long = runCatching {
    file.walkTopDown()
        .onEnter { directory -> !isSymlinkSafe(directory) }
        .filter { entry -> entry.isFile && !isSymlinkSafe(entry) }
        .sumOf { it.length() }
}.getOrDefault(0L)

private fun allocateUniqueProjectName(
    preferred: String?,
    dirName: String,
    usedNames: MutableSet<String>,
    isValidProjectName: (String) -> Boolean,
): String {
    val sanitized = dirName.trim()
        .filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
        .let { raw ->
            when {
                raw.isEmpty() -> "imported"
                !raw.first().isLetterOrDigit() -> "p-$raw"
                else -> raw
            }
        }
        .take(WorkspaceManager.MAX_PROJECT_NAME_LENGTH)
        .let { if (it == "sdcard") "p-sdcard" else it }
    val base = preferred?.takeIf { it != "sdcard" && isValidProjectName(it) } ?: sanitized
    if (base !in usedNames && isValidProjectName(base)) return base
    var suffixIndex = 2
    while (true) {
        val suffix = "-$suffixIndex"
        val trimmedBase = base.take((WorkspaceManager.MAX_PROJECT_NAME_LENGTH - suffix.length).coerceAtLeast(1))
        val candidate = "$trimmedBase$suffix"
        if (candidate !in usedNames && isValidProjectName(candidate)) return candidate
        suffixIndex++
    }
}

private fun isSymlinkSafe(file: File): Boolean =
    runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

private fun isInsideWorkspaceRoot(root: File, candidate: File): Boolean =
    candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)
