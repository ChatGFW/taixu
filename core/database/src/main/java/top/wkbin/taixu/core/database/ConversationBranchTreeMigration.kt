/** v97：独立会话分支的父会话关系与旧分支迁移来源。 */
package top.wkbin.taixu.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_96_97 = object : Migration(96, 97) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `harness_sessions` ADD COLUMN `parentSessionId` TEXT")
        db.execSQL("ALTER TABLE `harness_sessions` ADD COLUMN `branchOriginEntryId` TEXT")
        db.execSQL("ALTER TABLE `harness_sessions` ADD COLUMN `branchSourceLane` TEXT")
    }
}
