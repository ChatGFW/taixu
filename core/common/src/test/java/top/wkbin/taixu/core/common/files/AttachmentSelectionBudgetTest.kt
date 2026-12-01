package top.wkbin.taixu.core.common.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AttachmentSelectionBudgetTest {
    private val mb = 1024L * 1024L

    @Test
    fun `rejects batches exceeding count file cap or cumulative total`() {
        val budget = AttachmentSelectionBudget(
            maxFiles = 3,
            maxFileBytes = 10L * mb,
            maxTotalBytes = 15L * mb,
        )
        assertNull(budget.validateDeclaredSizes(listOf(null, 8L * mb, 7L * mb)))
        assertEquals(
            AttachmentSelectionBudget.MetadataRejectReason.TOO_MANY_FILES,
            budget.validateDeclaredSizes(listOf(1L, 1L, 1L, 1L)),
        )
        assertEquals(
            AttachmentSelectionBudget.MetadataRejectReason.FILE_TOO_LARGE,
            budget.validateDeclaredSizes(listOf(11L * mb)),
        )
        assertEquals(
            AttachmentSelectionBudget.MetadataRejectReason.TOTAL_TOO_LARGE,
            budget.validateDeclaredSizes(listOf(8L * mb, 8L * mb)),
        )
    }

    @Test
    fun `enforces remaining cumulative budget regardless of dishonest cursor sizes`() {
        val budget = AttachmentSelectionBudget(
            maxFiles = 4,
            maxFileBytes = 10L * mb,
            maxTotalBytes = 15L * mb,
        )
        assertEquals(10L * mb, budget.maxBytesForNext("uri-1"))
        budget.recordAccepted("uri-1", 9L * mb)
        assertEquals(6L * mb, budget.maxBytesForNext("uri-2"))
        budget.recordAccepted("uri-2", 6L * mb)
        assertEquals(0L, budget.maxBytesForNext("uri-3"))

        assertEquals(
            "单次最多添加 9 个附件，已跳过超出数量上限的 2 个文件",
            AttachmentSelectionBudget.formatCountOverflowNotice(11, 9),
        )
        assertNull(AttachmentSelectionBudget.formatCountOverflowNotice(9, 9))
    }
}
