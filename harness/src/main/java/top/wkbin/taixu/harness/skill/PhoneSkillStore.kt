package top.wkbin.taixu.harness.skill

import java.io.File
import kotlinx.serialization.json.Json

/**
 * 手机操控技能持久化存储与任务匹配索引。
 *
 * 目录结构：
 * - `<root>/<name>/SKILL.md`：经五节结构校验和脱敏后的技能正文
 * - `<root>/<name>/state.json`：生命周期状态（DRAFT/TRIAL/TRUSTED/DISABLED）与归属统计
 * - `<root>/.archive/<name>/<timestamp>.md`：最近 5 份历史版本快照，支持回退恢复
 */
class PhoneSkillStore(private val rootDir: File) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Synchronized
    fun saveDraft(
        record: PhoneSkillRecord,
        rawBody: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<PhoneSkillRecord> = runCatching {
        val sanitized = PhoneSkillSanitizer.sanitize(rawBody, record.apps.toSet())
        val validation = PhoneSkillValidator.validate(record.name, sanitized)
        require(validation.valid) { validation.error ?: "技能校验失败" }

        val skillDir = skillDir(record.name).apply { mkdirs() }
        val mdFile = File(skillDir, "SKILL.md")
        if (mdFile.isFile) {
            archiveSnapshot(record.name, mdFile.readText(), nowMs)
        }
        mdFile.writeText(renderMarkdown(record, sanitized))
        val stored = record.copy(updatedAtMs = nowMs)
        writeState(skillDir, stored)
        enforceDraftCap()
        stored
    }

    @Synchronized
    fun acceptDraft(name: String, nowMs: Long = System.currentTimeMillis()): PhoneSkillRecord? {
        val current = getRecord(name) ?: return null
        val next = PhoneSkillStateMachine.acceptDraft(current, nowMs)
        writeState(skillDir(name), next)
        return next
    }

    @Synchronized
    fun recordOutcome(
        name: String,
        outcome: PhoneSkillOutcome,
        nowMs: Long = System.currentTimeMillis(),
    ): PhoneSkillRecord? {
        val current = getRecord(name) ?: return null
        val next = PhoneSkillStateMachine.recordOutcome(current, outcome, nowMs)
        writeState(skillDir(name), next)
        return next
    }

    @Synchronized
    fun restore(name: String, nowMs: Long = System.currentTimeMillis()): PhoneSkillRecord? {
        val current = getRecord(name) ?: return null
        val next = PhoneSkillStateMachine.restore(current, nowMs)
        writeState(skillDir(name), next)
        return next
    }

    @Synchronized
    fun disable(name: String, nowMs: Long = System.currentTimeMillis()): PhoneSkillRecord? {
        val current = getRecord(name) ?: return null
        val next = PhoneSkillStateMachine.manualDisable(current, nowMs)
        writeState(skillDir(name), next)
        return next
    }

    @Synchronized
    fun delete(name: String): Boolean {
        if (!PhoneSkillValidator.NAME_REGEX.matches(name)) return false
        val deleted = skillDir(name).deleteRecursively()
        File(File(rootDir, ".archive"), name).deleteRecursively()
        return deleted
    }

    @Synchronized
    fun getRecord(name: String): PhoneSkillRecord? {
        if (!PhoneSkillValidator.NAME_REGEX.matches(name)) return null
        val stateFile = File(skillDir(name), "state.json")
        if (!stateFile.isFile) return null
        return runCatching { json.decodeFromString<PhoneSkillRecord>(stateFile.readText()) }.getOrNull()
    }

    @Synchronized
    fun readBody(name: String): String? {
        if (!PhoneSkillValidator.NAME_REGEX.matches(name)) return null
        val mdFile = File(skillDir(name), "SKILL.md")
        return if (mdFile.isFile) mdFile.readText() else null
    }

    @Synchronized
    fun listAll(): List<PhoneSkillRecord> {
        if (!rootDir.isDirectory) return emptyList()
        return rootDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.mapNotNull { getRecord(it.name) }
            ?.sortedByDescending { it.updatedAtMs }
            .orEmpty()
    }

    /**
     * 按任务目标与包名挑选可用的试用/常用技能索引（常用排在试用前，最多返回 [limit] 项）。
     */
    @Synchronized
    fun matchForTask(goal: String, packageName: String, limit: Int = 40): List<PhoneSkillRecord> {
        val active = listAll().filter {
            it.state == PhoneSkillState.TRUSTED || it.state == PhoneSkillState.TRIAL
        }
        val query = goal.trim().lowercase()
        val pkg = packageName.trim().lowercase()
        return active.sortedWith(
            compareByDescending<PhoneSkillRecord> { it.state == PhoneSkillState.TRUSTED }
                .thenByDescending { pkg.isNotEmpty() && it.apps.any { app -> app.equals(pkg, ignoreCase = true) } }
                .thenByDescending {
                    query.isNotEmpty() && (
                        it.displayName.lowercase().contains(query) ||
                            it.whenToUse.lowercase().contains(query) ||
                            it.description.lowercase().contains(query)
                        )
                }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.name },
        ).take(limit)
    }

    @Synchronized
    fun listArchivedVersions(name: String): List<File> {
        val dir = File(File(rootDir, ".archive"), name)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }
            ?.sortedByDescending { it.name }
            .orEmpty()
    }

    private fun skillDir(name: String): File = File(rootDir, name)

    private fun writeState(skillDir: File, record: PhoneSkillRecord) {
        skillDir.mkdirs()
        File(skillDir, "state.json").writeText(json.encodeToString(PhoneSkillRecord.serializer(), record))
    }

    private fun archiveSnapshot(name: String, content: String, nowMs: Long) {
        val dir = File(File(rootDir, ".archive"), name).apply { mkdirs() }
        File(dir, "$nowMs.md").writeText(content)
        val old = listArchivedVersions(name).drop(MAX_ARCHIVES_PER_SKILL)
        old.forEach { it.delete() }
    }

    private fun enforceDraftCap() {
        val drafts = listAll().filter { it.state == PhoneSkillState.DRAFT }
        if (drafts.size <= MAX_DRAFTS) return
        drafts.drop(MAX_DRAFTS).forEach { stale ->
            skillDir(stale.name).deleteRecursively()
        }
    }

    private fun renderMarkdown(record: PhoneSkillRecord, body: String): String = buildString {
        appendLine("---")
        appendLine("name: ${record.name}")
        appendLine("display: ${PhoneSkillSanitizer.sanitize(record.displayName, record.apps.toSet())}")
        appendLine("description: ${PhoneSkillSanitizer.sanitize(record.description, record.apps.toSet())}")
        appendLine("when-to-use: ${PhoneSkillSanitizer.sanitize(record.whenToUse, record.apps.toSet())}")
        if (record.apps.isNotEmpty()) appendLine("apps: [${record.apps.joinToString(", ")}]")
        appendLine("---")
        appendLine()
        append(body.trim())
        appendLine()
    }

    companion object {
        private const val MAX_ARCHIVES_PER_SKILL = 5
        private const val MAX_DRAFTS = 20
    }
}
