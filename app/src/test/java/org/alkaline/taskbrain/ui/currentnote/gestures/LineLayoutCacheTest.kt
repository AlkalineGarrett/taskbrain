package org.alkaline.taskbrain.ui.currentnote.gestures

import org.alkaline.taskbrain.ui.currentnote.LineState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Stage 2 of the index→line-ID refactor: `lineLayouts` is stored by line identity,
 * so a line's measured layout follows it across a reorder — the fix for the
 * selection-handle jump. `ordered(lines)` materializes the positional view in the
 * CURRENT line order.
 */
class LineLayoutCacheTest {

    private fun line(id: String) = LineState(id, branchIds = listOf(id))

    @Test
    fun `update creates then read-modify-writes an entry`() {
        val cache = LineLayoutCache()
        cache.update("a") { it.copy(height = 10f) }
        cache.update("a") { it.copy(prefixWidthPx = 3f) }
        val info = cache.get("a")!!
        assertEquals(10f, info.height, 0f)
        assertEquals(3f, info.prefixWidthPx, 0f)
    }

    @Test
    fun `retainOnly prunes entries whose line is gone`() {
        val cache = LineLayoutCache()
        cache.update("a") { it.copy(height = 1f) }
        cache.update("b") { it.copy(height = 2f) }
        cache.retainOnly(listOf("a"))
        assertEquals(1f, cache.get("a")!!.height, 0f)
        assertNull(cache.get("b"))
    }

    @Test
    fun `ordered follows a reordered lines list, keeping each line's own layout`() {
        val cache = LineLayoutCache()
        cache.update("a") { it.copy(height = 10f) }
        cache.update("b") { it.copy(height = 20f) }
        cache.update("c") { it.copy(height = 30f) }

        // Original order a,b,c
        assertEquals(
            listOf(10f, 20f, 30f),
            cache.ordered(listOf(line("a"), line("b"), line("c"))).map { it.height },
        )

        // Reorder to b,a,c (a move) — each line still reads ITS OWN layout at the
        // new position (the handle-jump fix: index-based storage would have b read
        // a's old entry here).
        assertEquals(
            listOf(20f, 10f, 30f),
            cache.ordered(listOf(line("b"), line("a"), line("c"))).map { it.height },
        )
    }

    @Test
    fun `ordered fills unmeasured lines with a zero layout`() {
        val cache = LineLayoutCache()
        cache.update("a") { it.copy(height = 10f) }
        val out = cache.ordered(listOf(line("a"), line("new")))
        assertEquals(10f, out[0].height, 0f)
        assertEquals(EMPTY_LINE_LAYOUT, out[1])
    }
}
