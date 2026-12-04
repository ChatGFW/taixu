package top.wkbin.taixu.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v96：新增 `bot_direct_sessions` 表，支持同一 Bot 拥有多个独立私聊会话，
 * 并把现有 `persona_bots.sessionId` 回填为各 Bot 的初始私聊会话。
 */
val MIGRATION_95_96 = object : Migration(95, 96) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `bot_direct_sessions` (" +
                "`botId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`botId`, `sessionId`), " +
                "FOREIGN KEY(`botId`) REFERENCES `persona_bots`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_bot_direct_sessions_sessionId` " +
                "ON `bot_direct_sessions` (`sessionId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_bot_direct_sessions_botId_createdAt` " +
                "ON `bot_direct_sessions` (`botId`, `createdAt`)",
        )
        db.execSQL(
            "INSERT OR IGNORE INTO `bot_direct_sessions` (`botId`, `sessionId`, `createdAt`) " +
                "SELECT `id`, `sessionId`, `updatedAt` FROM `persona_bots`",
        )
    }
}
