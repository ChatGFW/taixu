package top.wkbin.taixu.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class StorageTreemapLayoutTest {
    @Test fun tilesCoverTheCanvasProportionallyWithoutOverlap() {
        val items = listOf("a" to 600L, "b" to 300L, "c" to 120L, "d" to 60L, "e" to 6L, "zero" to 0L)
        val tiles = squarifyTreemap(items, 400f, 300f)
        assertEquals(5, tiles.size)
        val total = items.sumOf { it.second }.toFloat()
        tiles.forEach { tile ->
            val expected = 400f * 300f * tile.weight / total
            assertTrue("${tile.key} area", abs(tile.width * tile.height - expected) < 1f)
            assertTrue(tile.left >= -0.01f && tile.top >= -0.01f && tile.right <= 400.01f && tile.bottom <= 300.01f)
        }
        for (i in tiles.indices) for (j in i + 1 until tiles.size) {
            val a = tiles[i]; val b = tiles[j]
            val overlapW = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val overlapH = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            assertTrue("${a.key}/${b.key} overlap", overlapW <= 0.01f || overlapH <= 0.01f)
        }
    }

    @Test fun squarifiedTilesStayReasonablyCompact() {
        val tiles = squarifyTreemap((1..12).map { "k$it" to it * 10L }, 360f, 300f)
        val worst = tiles.maxOf { max(it.width / it.height, it.height / it.width) }
        assertTrue("worst aspect $worst", worst < 4f)
    }

    @Test fun degenerateInputsYieldNoTiles() {
        assertTrue(squarifyTreemap(listOf("a" to 1L), 0f, 100f).isEmpty())
        assertTrue(squarifyTreemap(listOf("a" to 0L), 100f, 100f).isEmpty())
    }

    @Test fun tailMergingKeepsLargeItemsAndSumsTheRest() {
        val (kept, rest) = mergeTreemapTail(listOf(1000L, 500L, 3L, 2L, 1L), { it }, maxItems = 4, minShare = 0.01)
        assertEquals(listOf(1000L, 500L), kept)
        assertEquals(6L, rest)
    }
}
