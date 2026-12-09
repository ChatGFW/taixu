package top.wkbin.taixu.runtime.gui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventTextStoreTest {

    private data class FakeEvent(val window: Int, val sourceKey: String)

    @Test
    fun `resolves per window lazily and replaces old text when cleared with empty string`() {
        val resolvedCalls = mutableListOf<String>()
        val store = EventTextStore<FakeEvent, String>(
            windowOf = { it.window },
            sourceOf = { ev ->
                resolvedCalls += ev.sourceKey
                ev.sourceKey
            },
        )

        store.add(FakeEvent(window = 1, sourceKey = "calc_display"), "12+")
        store.add(FakeEvent(window = 1, sourceKey = "calc_display"), "12+3")
        store.add(FakeEvent(window = 2, sourceKey = "other_box"), "ignored_until_w2")

        // Only window 1 events are resolved when querying window 1
        assertEquals("12+3", store.text("calc_display", window = 1))
        assertEquals(listOf("calc_display", "calc_display"), resolvedCalls)

        // Empty text explicitly clears cached value
        store.add(FakeEvent(window = 1, sourceKey = "calc_display"), "")
        assertEquals("", store.text("calc_display", window = 1))

        // Window 2 remains buffered and resolves when queried
        assertEquals("ignored_until_w2", store.text("other_box", window = 2))
    }

    @Test
    fun `queue overflow invalidates dropped window entries and respects lru bound`() {
        val store = EventTextStore<FakeEvent, String>(
            windowOf = { it.window },
            sourceOf = { it.sourceKey },
        )

        // Seed known entry in window 1
        store.add(FakeEvent(window = 1, sourceKey = "field_a"), "stale")
        assertEquals("stale", store.text("field_a", window = 1))

        // Overflow pending queue (>32 events) for window 1 -> evicts window 1 known cache
        for (i in 1..40) {
            store.add(FakeEvent(window = 1, sourceKey = "field_b"), "val_$i")
        }
        assertNull(store.text("field_a", window = 1))
        assertEquals("val_40", store.text("field_b", window = 1))

        // Exceed MAX_KNOWN (64) on window 3 -> oldest key evicted
        for (i in 1..70) {
            store.add(FakeEvent(window = 3, sourceKey = "k_$i"), "v_$i")
            store.text("k_$i", window = 3)
        }
        assertNull(store.text("k_1", window = 3))
        assertEquals("v_70", store.text("k_70", window = 3))
    }
}
