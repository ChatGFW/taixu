package top.wkbin.taixu.core.common.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SelectedFileBudgetTest {

    @Test
    fun `external budget checks metadata counts sizes and total cap`() {
        val budget = SelectedFileBudget(maxFiles = 2, maxBytes = 100, maxTotalBytes = 150)

        budget.checkMetadata(listOf(60L, 90L))
        budget.checkMetadata(listOf(null, 50L))

        val tooMany = assertThrows(IllegalArgumentException::class.java) {
            budget.checkMetadata(listOf(10L, 20L, 30L))
        }
        assertEquals("too-many-files", tooMany.message)

        val singleTooLarge = assertThrows(IllegalArgumentException::class.java) {
            budget.checkMetadata(listOf(101L))
        }
        assertEquals("too-large", singleTooLarge.message)

        val sumTooLarge = assertThrows(IllegalArgumentException::class.java) {
            budget.checkMetadata(listOf(80L, 80L))
        }
        assertEquals("too-large", sumTooLarge.message)
    }

    @Test
    fun `chunkSize reserves plus-one sentinel and accept enforces exact cumulative limit`() {
        val budget = SelectedFileBudget(maxFiles = 2, maxBytes = 100, maxTotalBytes = 140)

        assertEquals(101, budget.chunkSize("a"))
        budget.accept("a", 100)
        assertEquals(100, budget.fileBytes("a"))
        assertEquals(1, budget.chunkSize("a")) // reading 1 extra byte would prove dishonest length

        // Remaining total is 40 -> chunkSize("b") == 41
        assertEquals(41, budget.chunkSize("b"))
        budget.accept("b", 40)
        assertEquals(140, budget.totalBytes())

        assertThrows(IllegalArgumentException::class.java) {
            budget.accept("b", 1)
        }
    }

    @Test
    fun `own selection mode allows single file up to 30 MiB`() {
        val ownBudget = SelectedFileBudget(
            maxFiles = 1,
            maxBytes = SelectedFileBudget.OWN_MAX,
            maxTotalBytes = SelectedFileBudget.OWN_MAX,
            own = true,
        )
        ownBudget.accept("clip", SelectedFileBudget.OWN_MAX)
        assertEquals(SelectedFileBudget.OWN_MAX, ownBudget.totalBytes())

        assertThrows(IllegalArgumentException::class.java) {
            SelectedFileBudget(maxFiles = 2, maxBytes = 1024, maxTotalBytes = 2048, own = true)
        }
    }
}
