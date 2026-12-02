package top.wkbin.taixu.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 数据库升级 92 -> 93：新增工作区文件登记表与工作区清理日志表。 */
val MIGRATION_92_93 = object : Migration(92, 93) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `workspace_file_registry` (" +
                "`workspace` TEXT NOT NULL, `relativePath` TEXT NOT NULL, " +
                "`sessionId` TEXT NOT NULL, `originTool` TEXT NOT NULL, " +
                "`category` TEXT NOT NULL, `lifecycle` TEXT NOT NULL, " +
                "`purpose` TEXT NOT NULL, `deletable` INTEGER NOT NULL, " +
                "`rebuildable` INTEGER NOT NULL, `sha256` TEXT, " +
                "`sizeBytes` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`lastTouchedAt` INTEGER NOT NULL, PRIMARY KEY(`workspace`, `relativePath`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_workspace_file_registry_workspace` " +
                "ON `workspace_file_registry` (`workspace`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_workspace_file_registry_sessionId` " +
                "ON `workspace_file_registry` (`sessionId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_workspace_file_registry_workspace_category` " +
                "ON `workspace_file_registry` (`workspace`, `category`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `workspace_cleanup_logs` (" +
                "`id` TEXT NOT NULL, `planId` TEXT NOT NULL, `workspace` TEXT NOT NULL, " +
                "`triggeredBySessionId` TEXT, `executedAt` INTEGER NOT NULL, " +
                "`mode` TEXT NOT NULL, `deletedCount` INTEGER NOT NULL, " +
                "`releasedBytes` INTEGER NOT NULL, `trashedCount` INTEGER NOT NULL, " +
                "`trashedBytes` INTEGER NOT NULL, `skippedCount` INTEGER NOT NULL, " +
                "`failedCount` INTEGER NOT NULL, `trashBatchId` TEXT, " +
                "`summary` TEXT NOT NULL, PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_workspace_cleanup_logs_workspace_executedAt` " +
                "ON `workspace_cleanup_logs` (`workspace`, `executedAt`)",
        )
    }
}
