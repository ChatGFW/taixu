package top.wkbin.taixu.runtime.gui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusInputAndReadbackTest {

    @Test
    fun `observation tracks editor generations stale adapters and window matching`() {
        val obs = FocusInputObservation()
        val oldToken = obs.replaceAdapter()
        val editorA = FocusInputObservation.Editor("com.example.chat", fieldId = 42, inputType = 1, windowId = 7)

        obs.start(oldToken, editorA, start = 0, end = 0)
        val snap1 = obs.snapshot()!!
        assertEquals(1L, snap1.editorGeneration)
        assertTrue(obs.isCurrent(snap1))
        assertTrue(obs.isEditorCurrent(oldToken, snap1))

        // Selection callback increments revision, flips composition, preserves same editor generation
        obs.selection(oldToken, start = 3, end = 3, candidatesStart = 0, candidatesEnd = 3)
        val snap2 = obs.snapshot()!!
        assertEquals(1L, snap2.selectionRevision)
        assertEquals(FocusInputObservation.Composition.PRESENT, snap2.composition)
        assertFalse(obs.isCurrent(snap1))
        assertTrue(obs.isEditorCurrent(oldToken, snap1))

        assertNotNull(obs.editorFor("com.example.chat", "com.example.chat:id/input", windowId = 7) { _, id ->
            if (id == 42) "com.example.chat:id/input" else null
        })
        assertNull(obs.editorFor("com.example.chat", "com.example.chat:id/input", windowId = 99) { _, _ ->
            "com.example.chat:id/input"
        })

        // Replacing adapter invalidates stale token callbacks and editor checks
        val newToken = obs.replaceAdapter()
        assertFalse(obs.isEditorCurrent(oldToken, snap1))
        obs.start(oldToken, editorA, start = 0, end = 0)
        assertNull(obs.snapshot())

        obs.start(newToken, editorA, start = 0, end = 0)
        assertEquals(2L, obs.snapshot()!!.editorGeneration)
        obs.finish(newToken)
        assertNull(obs.snapshot())
    }

    @Test
    fun `focus readback compares absolute relative selection replacements and boundary errors`() {
        // 1) Absolute offset consistent insertion
        val absBefore = FocusReadback.Sample(text = "hello ", selectionStart = 6, selectionEnd = 6, offset = 10)
        val absAfter = FocusReadback.Sample(text = "hello world", selectionStart = 11, selectionEnd = 11, offset = 10)
        val absRes = FocusReadback.compare(absBefore, absAfter, inserted = "world")
        assertEquals(FocusReadback.Kind.LOCAL_CONSISTENT, absRes.kind)
        assertTrue(absRes.absoluteAlignment)

        // 2) Absolute offset shifted mismatch -> LOCAL_DIFFERENT
        val absMismatch = FocusReadback.Sample(text = "hello world", selectionStart = 11, selectionEnd = 11, offset = 11)
        assertEquals(
            FocusReadback.Kind.LOCAL_DIFFERENT,
            FocusReadback.compare(absBefore, absMismatch, inserted = "world").kind,
        )

        // 3) Relative alignment (unknown offset = -1) with selection replacement
        val relBefore = FocusReadback.Sample(text = "hi old end", selectionStart = 3, selectionEnd = 6, offset = -1)
        val relAfter = FocusReadback.Sample(text = "new end", selectionStart = 3, selectionEnd = 3, offset = -1)
        val relRes = FocusReadback.compare(relBefore, relAfter, inserted = "new")
        assertEquals(FocusReadback.Kind.LOCAL_CONSISTENT, relRes.kind)
        assertFalse(relRes.absoluteAlignment)

        // 4) Non-collapsed selection after insertion or malformed UTF-16 -> UNKNOWN
        val rangeAfter = FocusReadback.Sample(text = "hello world", selectionStart = 6, selectionEnd = 11, offset = 10)
        assertEquals(FocusReadback.Kind.UNKNOWN, FocusReadback.compare(absBefore, rangeAfter, "world").kind)
        assertEquals(FocusReadback.Kind.UNKNOWN, FocusReadback.compare(absBefore, absAfter, "\uD83D").kind)

        // 5) Splitting a surrogate pair in selectionStart -> UNKNOWN
        val emoji = "\uD83D\uDE80"
        val badSel = FocusReadback.Sample(text = emoji, selectionStart = 1, selectionEnd = 1, offset = 0)
        assertEquals(FocusReadback.Kind.UNKNOWN, FocusReadback.compare(badSel, absAfter, "x").kind)
    }
}
