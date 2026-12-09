package top.wkbin.taixu.runtime.reminder

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReminderLedgerAndTimeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `time resolver distinguishes unique dst gap and dst overlap`() {
        val unique = ReminderTimeResolver.resolveLocal("2026-06-15", "09:30", "Asia/Shanghai")
        assertEquals(ReminderTimeResolver.ResolutionKind.UNIQUE, unique.kind)
        assertNotNull(unique.singleEpochMs())

        // 2024-03-10 02:30 in America/New_York was skipped by spring-forward DST
        val gap = ReminderTimeResolver.resolveLocal("2024-03-10", "02:30", "America/New_York")
        assertEquals(ReminderTimeResolver.ResolutionKind.GAP, gap.kind)
        assertTrue(gap.moments.isEmpty())

        // 2024-11-03 01:30 in America/New_York occurred twice during fall-back DST
        val overlap = ReminderTimeResolver.resolveLocal("2024-11-03", "01:30", "America/New_York")
        assertEquals(ReminderTimeResolver.ResolutionKind.OVERLAP, overlap.kind)
        assertEquals(2, overlap.moments.size)

        val rel = ReminderTimeResolver.resolveDelayMinutes(15, nowMs = 1_700_000_000_000L, zoneId = "Asia/Shanghai")
        assertEquals(1_700_000_900_000L, rel.singleEpochMs())
    }

    @Test
    fun `ledger persists recovers corrupt file and supports scheduler fire cancel and boot recovery`() {
        val storage = File(tempFolder.root, "reminders/ledger.json")
        var nowMs = 1_700_000_000_000L
        val scheduled = linkedMapOf<String, Long>()
        val notified = mutableListOf<Pair<String, Boolean>>()

        val gateway = object : ReminderAlarmGateway {
            override fun schedule(id: String, triggerAtMs: Long): Boolean {
                scheduled[id] = triggerAtMs
                return true
            }
            override fun cancel(id: String) {
                scheduled.remove(id)
            }
            override fun notifyReminder(entry: ReminderEntry, missed: Boolean) {
                notified += entry.id to missed
            }
        }

        val scheduler1 = ReminderScheduler(ReminderLedger(storage), gateway, clockMs = { nowMs })
        val first = scheduler1.scheduleAfterMinutes("交周报", 10).getOrThrow()
        val second = scheduler1.scheduleAfterMinutes("开站会", 60).getOrThrow()
        val third = scheduler1.scheduleAfterMinutes("将被取消", 120).getOrThrow()
        assertEquals(3, scheduler1.listActive().size)
        assertNotNull(scheduler1.cancel(third.id))
        assertEquals(2, scheduler1.listActive().size)

        // Fire first reminder normally
        scheduler1.onAlarmFired(first.id)
        assertEquals(listOf(first.id to false), notified)
        assertEquals(1, scheduler1.listActive().size)

        // Simulate reboot after second reminder already expired + add another future one before reboot
        val fourth = scheduler1.scheduleAfterMinutes("未来提醒", 180).getOrThrow()
        nowMs += 90 * 60_000L
        scheduled.clear()
        val scheduler2 = ReminderScheduler(ReminderLedger(storage), gateway, clockMs = { nowMs })
        val (missedCount, rescheduledCount) = scheduler2.recoverAll()
        assertEquals(1, missedCount)
        assertEquals(1, rescheduledCount)
        assertTrue(notified.contains(second.id to true))
        assertTrue(scheduled.containsKey(fourth.id))

        // Corrupt JSON recovery returns empty ledger cleanly without throwing
        val corruptFile = tempFolder.newFile("corrupt-ledger.json").apply { writeText("{bad json") }
        val recovered = ReminderLedger(corruptFile)
        assertTrue(recovered.listActive().isEmpty())
    }
}
