package top.wkbin.taixu.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BotAlignmentMigration94To95Test {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun `94 to 95 adds bot privacy columns and group todos and secrets tables`() {
        val path = InstrumentationRegistry.getInstrumentation().targetContext
            .getDatabasePath("bot-alignment-94-95.db").absolutePath
        helper.createDatabase(path, 94).close()
        helper.runMigrationsAndValidate(path, 95, true, MIGRATION_94_95).use { db ->
            db.query("PRAGMA table_info(`persona_bots`)").use { cursor ->
                val cols = mutableSetOf<String>()
                val idx = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) cols += cursor.getString(idx)
                assertTrue(cols.contains("isPrivate"))
                assertTrue(cols.contains("workspacePath"))
                assertTrue(cols.contains("approvalMode"))
            }
            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='group_todos'").use {
                assertTrue(it.moveToFirst())
            }
            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='bot_secrets'").use {
                assertTrue(it.moveToFirst())
            }
        }
    }
}
