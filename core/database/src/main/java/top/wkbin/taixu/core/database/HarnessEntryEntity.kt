package top.wkbin.taixu.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Immutable node in a session conversation tree. */
@Entity(
    tableName = "harness_entries",
    indices = [
        Index(value = ["id"], unique = true),
        Index(value = ["sessionId", "sequence"]),
        Index(value = ["sessionId", "parentId"]),
    ],
)
data class HarnessEntryEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val id: String,
    val sessionId: String,
    val parentId: String?,
    val createdAt: Long,
    /** message | compaction | branch_summary | custom */
    val entryType: String,
    /** user | assistant | tool_call | tool_result, or an application custom type. */
    val customType: String? = null,
    val payloadJson: String,
    /**
     * payload 的格式版本（借鉴 DSH session format version）。
     * 写入方恒为当前版本；读取方对更高版本按腐坏处理（应用降级）、更低版本走相邻迁移链。
     * 旧数据迁移时统一回填 1（ = 当前格式）。
     */
    @ColumnInfo(defaultValue = "1") val payloadVersion: Int = 1,
)

/**
 * 会话树拓扑与轻量元数据行（不含 payloadJson）：供分支浏览器与子任务起点定位构建父子链，
 * 避免全表拉取大体积 payloadJson 与还原外置 Blob 文件导致 Java 堆 OOM。
 */
data class HarnessEntryHeader(
    val sequence: Long,
    val id: String,
    val parentId: String?,
    val createdAt: Long,
    val entryType: String,
    val customType: String?,
)

/**
 * 用量统计的 SQL 聚合行（按会话 + 消息类型分组）。
 *
 * 存在的意义：避免把整张 harness_entries（含巨大 payloadJson）读进内存造成 OOM。
 * 所有数值均在 SQLite 侧用 json_extract / LENGTH 算出，Kotlin 只接收几十行标量。
 */

/**
 * 跨会话消息全文搜索命中行（会话侧栏「消息命中」分组 / 历史检索共用）。
 * excerpt 是 SQLite 侧以命中点为中心截出的窗口（instr 大小写敏感，未命中时回退前缀），
 * 全文不进内存；payloadJson 被大载荷 blob 化的消息不参与搜索（与 LIKE 分支检索同口径）。
 */
data class MessageSearchHitRow(
    val sessionId: String,
    val sessionTitle: String?,
    val messageId: String,
    val isUser: Boolean,
    val createdAt: Long,
    val excerpt: String,
)
data class UsageAggregateRow(
    val sessionId: String,
    val customType: String?,
    val entryCount: Int,
    val promptTokens: Long,
    val completionTokens: Long,
    val cachedTokens: Long,
    val textChars: Long,
    val reasoningChars: Long,
)

/**
 * 按「本地日 + 会话 + 类型」聚合的用量行（供热力图/趋势使用，同样不携带 payloadJson）。
 *
 * [localEpochDay] 是把 `createdAt` 加上调用方传入的时区偏移后再按 86400000ms 取整，
 * 与 `Instant.atZone(zone).toLocalDate().toEpochDay()` 同口径（同一偏移下）。
 * Token 列与 [UsageAggregateRow] 使用同一套 json_extract + json_valid 守卫。
 */
data class DailyCountRow(
    val localEpochDay: Long,
    val sessionId: String,
    val customType: String?,
    val entryCount: Int,
    val promptTokens: Long,
    val completionTokens: Long,
    val cachedTokens: Long,
    val textChars: Long,
    val reasoningChars: Long,
)
