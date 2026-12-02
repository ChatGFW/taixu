package top.wkbin.taixu.runtime

/** 风险描述删除后果；READONLY 表示需要通过所属业务管理，而非文件批量删除。 */
enum class StorageRiskLevel { SAFE, CAUTION, DANGEROUS, READONLY }

/**
 * 单条归属规则的统计结果。
 *
 * [group] 是分类内的二级分组（发行版 ID、项目名或「应用」），UI 据此组织树形明细；
 * [fileCount] / [newestModified] 只统计按最长路径规则归属到本条目的普通文件。
 */
data class StorageEntry(
    val id: String,
    val name: String,
    val detail: String = "",
    val bytes: Long,
    val cleanable: Boolean = false,
    val riskLevel: StorageRiskLevel = StorageRiskLevel.READONLY,
    val cleanupHint: String? = null,
    val path: String? = null,
    val subItems: List<StorageEntry> = emptyList(),
    val reclaimableBytes: Long = 0L,
    val group: String = "",
    val fileCount: Int = 0,
    val newestModified: Long = 0L,
)

data class StorageCategory(
    val id: String,
    val name: String,
    val description: String = "",
    val bytes: Long,
    val cleanable: Boolean = false,
    val riskLevel: StorageRiskLevel = StorageRiskLevel.READONLY,
    val cleanupHint: String? = null,
    val entries: List<StorageEntry> = emptyList(),
    val reclaimableBytes: Long = 0L,
    val fileCount: Int = 0,
)

/** 按扩展名归类的文件类型统计。 */
data class StorageTypeStat(val id: String, val name: String, val bytes: Long, val fileCount: Int)

/** 按最后修改时间划分的冷热分布。 */
data class StorageAgeStat(val id: String, val name: String, val bytes: Long, val fileCount: Int)

/** 按单文件体积划分的分布。 */
data class StorageSizeBucket(val id: String, val name: String, val bytes: Long, val fileCount: Int)

/** 扫描到的大文件；[displayPath] 已去掉应用私有根前缀，[categoryId] 指向归属分类。 */
data class StorageLargeFile(
    val displayPath: String,
    val bytes: Long,
    val modified: Long,
    val categoryId: String,
    val entryName: String,
)

data class StorageUsage(
    val availableBytes: Long = 0L,
    val safeCleanableBytes: Long = 0L,
    val cautionCleanableBytes: Long = 0L,
    val categories: List<StorageCategory> = emptyList(),
    val scannedAt: Long = System.currentTimeMillis(),
    val projectCleanableBytes: Long = 0L,
    val scanWarnings: List<String> = emptyList(),
    val excludedMountPointCount: Int = 0,
    val deviceTotalBytes: Long = 0L,
    val totalFiles: Int = 0,
    val totalDirectories: Int = 0,
    val scanDurationMs: Long = 0L,
    val fileTypes: List<StorageTypeStat> = emptyList(),
    val ageBuckets: List<StorageAgeStat> = emptyList(),
    val sizeBuckets: List<StorageSizeBucket> = emptyList(),
    val largestFiles: List<StorageLargeFile> = emptyList(),
) {
    /** 文件逻辑大小，不等同于 Android 设置中的应用磁盘分配量。 */
    val totalManagedBytes: Long get() = categories.sumOf { it.bytes }
    val totalReclaimableBytes: Long get() = categories.sumOf { it.reclaimableBytes }
}
