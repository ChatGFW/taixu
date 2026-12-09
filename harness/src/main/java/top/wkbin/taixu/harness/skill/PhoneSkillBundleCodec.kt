package top.wkbin.taixu.harness.skill

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PhoneSkillBundleEntry(
    val record: PhoneSkillRecord,
    val body: String,
    val script: PhoneSkillScript? = null,
)

@Serializable
data class PhoneSkillBundle(
    val formatVersion: Int = CURRENT_VERSION,
    val exportedAtMs: Long,
    val entries: List<PhoneSkillBundleEntry>,
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

data class SkillBundleImportReport(
    val importedNames: List<String>,
    val skipped: List<Pair<String, String>>,
)

/**
 * 脱敏手机技能包（JSON）导出与导入编解码器，便于备份及跨设备迁移。
 *
 * - 导出前重新执行结构、敏感词与脚本校验，并归零本地统计计数与强制降级为 `DRAFT`；
 * - 导入时严禁自动信任外源脚本，一律以 `DRAFT` 状态入库并单独持久化已校验的 `script.json`。
 */
object PhoneSkillBundleCodec {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun exportJson(
        store: PhoneSkillStore,
        names: List<String>? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<String> = runCatching {
        val targetNames = names?.toSet()
        val records = store.listAll().filter { rec ->
            targetNames == null || rec.name in targetNames
        }
        val entries = records.mapNotNull { rec ->
            val rawBody = store.readBody(rec.name) ?: return@mapNotNull null
            val body = stripFrontMatter(rawBody)
            if (!PhoneSkillValidator.validate(rec.name, body).valid) return@mapNotNull null
            val script = store.readScript(rec.name)?.also { it.validate() }
            val cleanRecord = rec.copy(
                state = PhoneSkillState.DRAFT,
                successCount = 0,
                missCount = 0,
                voidCount = 0,
                disableReason = null,
                recentOutcomes = emptyList(),
                learnedFrom = "bundle-export",
            )
            PhoneSkillBundleEntry(record = cleanRecord, body = body, script = script)
        }
        require(entries.isNotEmpty()) { "没有可导出的有效手机技能" }
        json.encodeToString(
            PhoneSkillBundle.serializer(),
            PhoneSkillBundle(
                formatVersion = PhoneSkillBundle.CURRENT_VERSION,
                exportedAtMs = nowMs,
                entries = entries,
            ),
        ) + "\n"
    }

    fun importJson(
        store: PhoneSkillStore,
        rawJson: String,
    ): Result<SkillBundleImportReport> = runCatching {
        val bundle = json.decodeFromString(PhoneSkillBundle.serializer(), rawJson)
        require(bundle.formatVersion == PhoneSkillBundle.CURRENT_VERSION) {
            "不支持的技能包版本：${bundle.formatVersion}"
        }
        require(bundle.entries.size <= MAX_IMPORT_ENTRIES) {
            "技能包条目数超过上限（最多 $MAX_IMPORT_ENTRIES 条）"
        }

        val imported = mutableListOf<String>()
        val skipped = mutableListOf<Pair<String, String>>()
        for (entry in bundle.entries) {
            val rec = entry.record
            val body = stripFrontMatter(entry.body)
            val safeRecord = rec.copy(
                state = PhoneSkillState.DRAFT,
                successCount = 0,
                missCount = 0,
                voidCount = 0,
                disableReason = null,
                recentOutcomes = emptyList(),
            )
            val saved = store.saveDraft(safeRecord, body)
            if (saved.isFailure) {
                skipped += rec.name to (saved.exceptionOrNull()?.message ?: "正文校验未通过")
                continue
            }
            val script = entry.script
            if (script != null) {
                val scriptResult = runCatching { script.validate() }
                    .mapCatching { store.saveScript(rec.name, script).getOrThrow() }
                if (scriptResult.isFailure) {
                    skipped += rec.name to "脚本被拒：${scriptResult.exceptionOrNull()?.message ?: "格式非法"}"
                    continue
                }
            }
            imported += rec.name
        }
        SkillBundleImportReport(importedNames = imported, skipped = skipped)
    }

    private fun stripFrontMatter(raw: String): String {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith("---")) return raw.trim()
        val endIdx = trimmed.indexOf("\n---", startIndex = 3)
        if (endIdx < 0) return raw.trim()
        return trimmed.substring(endIdx + 4).trim()
    }

    private const val MAX_IMPORT_ENTRIES = 64
}
