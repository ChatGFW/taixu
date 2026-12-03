package com.ai.assistance.showerclient

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowerServerLogTest {

    @After
    fun tearDown() {
        ShowerEnvironment.shellRunner = null
        ShowerEnvironment.workDirCandidates = listOf(
            "/data/local/tmp",
            "/data/data/com.android.shell/files",
        )
    }

    @Test
    fun readRecentServerLogFallsBackToFirstCandidatePath() = runBlocking {
        var executedCmd: String? = null
        ShowerEnvironment.workDirCandidates = listOf("/data/data/com.android.shell/files")
        ShowerEnvironment.shellRunner = ShellRunner { cmd, _ ->
            executedCmd = cmd
            ShellCommandResult(
                success = true,
                stdout = "2026-12-03 14:40:00.000 ensureDisplay failed: SecurityException",
                stderr = "",
                exitCode = 0,
            )
        }
        val log = ShowerServerManager.readRecentServerLog()
        assertTrue(executedCmd!!.contains("/data/data/com.android.shell/files/shower.log"))
        assertEquals("2026-12-03 14:40:00.000 ensureDisplay failed: SecurityException", log)
    }

    @Test
    fun readRecentServerLogReturnsNullWhenEmpty() = runBlocking {
        ShowerEnvironment.shellRunner = ShellRunner { _, _ ->
            ShellCommandResult(success = true, stdout = "   ", stderr = "", exitCode = 0)
        }
        assertNull(ShowerServerManager.readRecentServerLog())
    }
}
