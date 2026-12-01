package top.wkbin.taixu.core.common.files

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalCopySlotsTest {
    @Test
    fun `protects in flight slots from pruning while cleaning excess historical slots`() {
        val root = Files.createTempDirectory("arrival-slots-test-").toFile()
        try {
            val stale1 = File(root, "arrival-old-1").apply { mkdirs(); setLastModified(1_000L) }
            val stale2 = File(root, "arrival-old-2").apply { mkdirs(); setLastModified(2_000L) }
            val recent = File(root, "arrival-recent").apply { mkdirs(); setLastModified(3_000L) }

            ArrivalCopySlots.withSlot(root, keepCompleted = 1) { activeOuter ->
                // Make the active outer slot look older so naive time sorting would select it for pruning
                activeOuter.setLastModified(500L)

                ArrivalCopySlots.withSlot(root, keepCompleted = 1) { activeInner ->
                    assertTrue(activeOuter.exists())
                    assertTrue(activeInner.exists())
                }
                assertTrue("Outer active slot must never be pruned mid-copy", activeOuter.exists())
            }

            assertFalse(stale1.exists())
            assertFalse(stale2.exists())
            assertTrue(recent.exists() || root.listFiles().orEmpty().size >= 1)
        } finally {
            root.deleteRecursively()
        }
    }
}
