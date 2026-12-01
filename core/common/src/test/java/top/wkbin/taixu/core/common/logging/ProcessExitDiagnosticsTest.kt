package top.wkbin.taixu.core.common.logging

import android.app.ActivityManager.RunningAppProcessInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessExitDiagnosticsTest {
    @Test
    fun `maps android exit reasons and importance levels into readable labels`() {
        assertEquals("系统低内存强杀 (LMK)", ProcessExitDiagnostics.reasonLabel(ProcessExitDiagnostics.REASON_LOW_MEMORY))
        assertEquals("主线程无响应 (ANR)", ProcessExitDiagnostics.reasonLabel(ProcessExitDiagnostics.REASON_ANR))
        assertEquals("后台资源超限被杀", ProcessExitDiagnostics.reasonLabel(ProcessExitDiagnostics.REASON_EXCESSIVE_RESOURCE_USAGE))
        assertEquals("系统冻结态终止", ProcessExitDiagnostics.reasonLabel(ProcessExitDiagnostics.REASON_FREEZER))
        assertEquals("未知原因 (99)", ProcessExitDiagnostics.reasonLabel(99))

        assertEquals("前台服务", ProcessExitDiagnostics.importanceLabel(RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE))
        assertEquals("缓存后台", ProcessExitDiagnostics.importanceLabel(RunningAppProcessInfo.IMPORTANCE_CACHED))
    }

    @Test
    fun `formats content free summary without raw descriptions`() {
        val snapshot = ProcessExitSnapshot(
            supported = true,
            available = true,
            records = listOf(
                ProcessExitRecord(
                    timestampMs = 1_700_000_000_000L,
                    reasonCode = ProcessExitDiagnostics.REASON_LOW_MEMORY,
                    reasonLabel = ProcessExitDiagnostics.reasonLabel(ProcessExitDiagnostics.REASON_LOW_MEMORY),
                    status = 9,
                    importance = RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
                    importanceLabel = ProcessExitDiagnostics.importanceLabel(RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE),
                    pssKb = 256L * 1024L,
                    rssKb = 512L * 1024L,
                ),
            ),
        )
        val summary = ProcessExitDiagnostics.formatSummary(snapshot)
        assertTrue(summary.contains("系统低内存强杀 (LMK)"))
        assertTrue(summary.contains("importance=前台服务"))
        assertTrue(summary.contains("PSS=256.0MB"))
        assertTrue(summary.contains("RSS=512.0MB"))
    }
}
