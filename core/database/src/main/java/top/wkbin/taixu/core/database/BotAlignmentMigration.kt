package top.wkbin.taixu.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 94 → 95：
 * - `persona_bots` 增加 `isPrivate`、`workspacePath`、`approvalMode`
 * - 新增 `group_todos`（群聊共享待办清单）
 * - 新增 `bot_secrets`（Bot 密钥请求与加密凭据仓）
 */
val MIGRATION_94_95 = object : Migration(94, 95) {
    override fun migrate(db: SupportSQLiteDatabase) {
        if (!db.hasBotColumn("persona_bots", "isPrivate")) {
            db.execSQL("ALTER TABLE `persona_bots` ADD COLUMN `isPrivate` INTEGER NOT NULL DEFAULT 0")
        }
        if (!db.hasBotColumn("persona_bots", "workspacePath")) {
            db.execSQL("ALTER TABLE `persona_bots` ADD COLUMN `workspacePath` TEXT DEFAULT NULL")
        }
        if (!db.hasBotColumn("persona_bots", "approvalMode")) {
            db.execSQL("ALTER TABLE `persona_bots` ADD COLUMN `approvalMode` TEXT DEFAULT NULL")
        }
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `group_todos` (" +
                "`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`done` INTEGER NOT NULL, `assigneeBotId` TEXT, `createdByBotId` TEXT, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`groupId`) REFERENCES `group_chats`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_group_todos_groupId_createdAt` " +
                "ON `group_todos` (`groupId`, `createdAt`)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `bot_secrets` (" +
                "`name` TEXT NOT NULL, `purpose` TEXT NOT NULL, `scopeBotId` TEXT, " +
                "`requestedByBotId` TEXT, `ciphertext` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`name`))",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_bot_secrets_scopeBotId` ON `bot_secrets` (`scopeBotId`)")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_bot_secrets_requestedByBotId` " +
                "ON `bot_secrets` (`requestedByBotId`)",
        )
    }
}

private fun SupportSQLiteDatabase.hasBotColumn(table: String, column: String): Boolean =
    query("PRAGMA table_info(`$table`)").use { cursor ->
        val nameIndex = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) {
            if (cursor.getString(nameIndex) == column) return true
        }
        false
    }
