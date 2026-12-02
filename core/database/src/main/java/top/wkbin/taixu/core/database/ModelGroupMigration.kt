package top.wkbin.taixu.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 数据库升级 93 -> 94：新增故障转移模型组表与有序成员关联表。 */
val MIGRATION_93_94 = object : Migration(93, 94) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `model_groups` (" +
                "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, " +
                "`fallbackPolicy` TEXT NOT NULL, `isActive` INTEGER NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_model_groups_name` ON `model_groups` (`name`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `model_group_members` (" +
                "`groupId` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, " +
                "`modelId` TEXT NOT NULL, `modelVariant` TEXT, `enabled` INTEGER NOT NULL, " +
                "PRIMARY KEY(`groupId`, `sortOrder`))",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_model_group_members_groupId` " +
                "ON `model_group_members` (`groupId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_model_group_members_modelId` " +
                "ON `model_group_members` (`modelId`)",
        )
    }
}
