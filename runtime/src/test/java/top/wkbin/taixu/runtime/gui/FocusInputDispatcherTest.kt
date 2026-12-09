package top.wkbin.taixu.runtime.gui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusInputDispatcherTest {

    @Test
    fun `classifyOutcome isolates attempted commits from retryable failures`() {
        val before = FocusReadback.Sample(text = "hello ", selectionStart = 6, selectionEnd = 6, offset = 0)
        val consistentAfter = FocusReadback.Sample(text = "hello world", selectionStart = 11, selectionEnd = 11, offset = 0)
        val mismatchAfter = FocusReadback.Sample(text = "hello other", selectionStart = 11, selectionEnd = 11, offset = 0)

        // Attempted + consistent -> COMMITTED_VERIFIED
        val verified = FocusInputDispatcher33.classifyOutcome(
            attempted = true,
            before = before,
            after = consistentAfter,
            inserted = "world",
        )
        assertEquals(FocusInputCommitStatus.COMMITTED_VERIFIED, verified.status)

        // Attempted + mismatch or missing after -> COMMITTED_UNVERIFIED (never fall back to append!)
        val mismatched = FocusInputDispatcher33.classifyOutcome(
            attempted = true,
            before = before,
            after = mismatchAfter,
            inserted = "world",
        )
        assertEquals(FocusInputCommitStatus.COMMITTED_UNVERIFIED, mismatched.status)

        val unknownAfter = FocusInputDispatcher33.classifyOutcome(
            attempted = true,
            before = before,
            after = null,
            inserted = "world",
        )
        assertEquals(FocusInputCommitStatus.COMMITTED_UNVERIFIED, unknownAfter.status)

        // Not attempted -> UNAVAILABLE or FAILED (safe to fall back to clipboard/input)
        val failed = FocusInputDispatcher33.classifyOutcome(
            attempted = false,
            before = before,
            after = null,
            inserted = "world",
            error = IllegalStateException("focus moved before dispatch"),
        )
        assertEquals(FocusInputCommitStatus.FAILED, failed.status)
        assertTrue(failed.detail.contains("focus moved before dispatch"))

        val unavailable = FocusInputDispatcher33.classifyOutcome(
            attempted = false,
            before = before,
            after = null,
            inserted = "world",
        )
        assertEquals(FocusInputCommitStatus.UNAVAILABLE, unavailable.status)
    }

    @Test
    fun `commitWithReadback returns UNAVAILABLE when captureOnMain returns null`() = runBlocking {
        val outcome = FocusInputDispatcher33.commitWithReadback(
            captureOnMain = { null },
            text = "你好",
        )
        assertEquals(FocusInputCommitStatus.UNAVAILABLE, outcome.status)
    }
}
